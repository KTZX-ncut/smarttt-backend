import re
import json
import random
import pandas as pd
from time import sleep
from openai import OpenAI
import httpx
from llm_network_diagnostics import connection_details
import sys
import os
import time


# 强制标准输出使用UTF-8
for stream in (sys.stdout, sys.stderr):
    if hasattr(stream, "reconfigure"):
        stream.reconfigure(
            encoding="utf-8",
            write_through=True
        )


def parse_ai_json(content):
    """剔除思考过程和外层Markdown标签，再解析JSON。"""
    if not isinstance(content, str) or not content.strip():
        raise ValueError("AI返回内容为空")

    content = re.sub(
        r"<think>.*?</think>",
        "",
        content,
        flags=re.DOTALL | re.IGNORECASE
    ).strip()

    content = re.sub(
        r"\A```(?:json)?\s*",
        "",
        content,
        flags=re.IGNORECASE
    )
    content = re.sub(r"\s*```\Z", "", content).strip()

    return json.loads(content)


def validate_configs(data):
    """校验Java传入的逐题配置及数量。"""
    if not isinstance(data, dict):
        raise ValueError("参数文件必须为JSON对象")

    configs = data.get("questionConfigs")

    if not isinstance(configs, list) or not configs:
        raise ValueError("questionConfigs必须为非空数组")

    question_ids = set()
    objective_count = 0
    subjective_count = 0

    for index, config in enumerate(configs):
        prefix = f"第{index + 1}题"

        if not isinstance(config, dict):
            raise ValueError(f"{prefix}配置必须为对象")

        question_id = config.get("questionId")

        if not isinstance(question_id, str) or not question_id.strip():
            raise ValueError(f"{prefix}编号不能为空")

        if question_id in question_ids:
            raise ValueError(f"题目编号重复：{question_id}")

        question_ids.add(question_id)

        question_type = config.get("type")

        if (
            type(question_type) is not int
            or question_type not in (1, 2, 3, 4, 5)
        ):
            raise ValueError(f"{prefix}题型必须为1至5的整数")

        full_score = config.get("fullScore")
        if full_score is not None and (type(full_score) is not int or not 1 <= full_score <= 100):
            raise ValueError(f"{prefix}满分必须为1至100的整数")

        selected_ids = config.get("selectedKwaIds")

        if (
            not isinstance(selected_ids, list)
            or not selected_ids
            or any(
                not isinstance(value, str) or not value.strip()
                for value in selected_ids
            )
        ):
            raise ValueError(f"{prefix}必须选择有效的KWA")

        # 去重，并保留用户选择顺序
        selected_ids = list(dict.fromkeys(selected_ids))
        config["selectedKwaIds"] = selected_ids

        kwa_list = config.get("kwaList")

        if not isinstance(kwa_list, list) or not kwa_list:
            raise ValueError(f"{prefix}缺少KWA详细信息")

        kwa_by_id = {}

        for kwa in kwa_list:
            if not isinstance(kwa, dict):
                raise ValueError(f"{prefix}的KWA信息必须为对象")

            kwa_id = kwa.get("kwaId")

            if not isinstance(kwa_id, str) or kwa_id not in selected_ids:
                raise ValueError(f"{prefix}的KWA详细信息包含无效ID")

            if kwa_id in kwa_by_id:
                raise ValueError(f"{prefix}的KWA详细信息重复")

            kwa_by_id[kwa_id] = kwa

        if set(kwa_by_id) != set(selected_ids):
            raise ValueError(f"{prefix}的KWA详细信息不完整")

        config["kwaList"] = [
            kwa_by_id[kwa_id]
            for kwa_id in selected_ids
        ]

        if question_type == 5:
            subjective_count += 1
        else:
            objective_count += 1

    expected_counts = {
        "objectiveQuestionCount": objective_count,
        "subjectiveQuestionCount": subjective_count,
        "questionCount": len(configs)
    }

    for field, expected_count in expected_counts.items():
        value = data.get(field)

        if type(value) is not int or value != expected_count:
            raise ValueError(
                f"{field}与逐题配置不一致，应为{expected_count}"
            )

    return configs


def allocate_levels(question_count):
    """整批题目按约40%、40%、20%分配难度。"""
    raw_counts = [
        question_count * 0.4,
        question_count * 0.4,
        question_count * 0.2
    ]

    counts = [int(value) for value in raw_counts]

    remaining = question_count - sum(counts)

    # 将取整后剩余的题目分给小数部分较大的难度组
    order = sorted(
        range(3),
        key=lambda i: raw_counts[i] - counts[i],
        reverse=True
    )

    for i in order[:remaining]:
        counts[i] += 1

    levels = []

    for level, count in enumerate(counts, start=1):
        levels.extend([level] * count)

    random.shuffle(levels)
    return levels


def validate_result(result, config, target_level):
    """校验单道题的返回结果。"""
    if not isinstance(result, dict):
        raise ValueError("每道题的结果必须为JSON对象")

    if result.get("questionId") != config["questionId"]:
        raise ValueError("返回题目编号与配置不一致")

    if (
        type(result.get("type")) is not int
        or result["type"] != config["type"]
    ):
        raise ValueError(
            f"题目{config['questionId']}返回题型与配置不一致"
        )

    status = result.get("status")

    if status not in ("success", "incompatible"):
        raise ValueError("status必须为success或incompatible")

    selected_ids = set(config["selectedKwaIds"])
    covered_ids = result.get("coveredKwaIds")
    missing_ids = result.get("missingKwaIds")

    for field, ids in (
        ("coveredKwaIds", covered_ids),
        ("missingKwaIds", missing_ids)
    ):
        if (
            not isinstance(ids, list)
            or any(not isinstance(value, str) for value in ids)
        ):
            raise ValueError(f"{field}必须为字符串数组")

        if len(ids) != len(set(ids)):
            raise ValueError(f"{field}不能包含重复ID")

        if not set(ids).issubset(selected_ids):
            raise ValueError(f"{field}包含本题未选择的KWA")

    covered_set = set(covered_ids)
    missing_set = set(missing_ids)

    if covered_set & missing_set:
        raise ValueError("已覆盖与未覆盖KWA不能重叠")

    if covered_set | missing_set != selected_ids:
        raise ValueError("覆盖信息必须包含本题全部所选KWA")

    if status == "incompatible":
        reason = result.get("reason")

        if not isinstance(reason, str) or not reason.strip():
            raise ValueError("无法组合时必须说明原因")

        if not missing_ids:
            raise ValueError("无法组合时必须列出未覆盖KWA")

        # 不把不完整题目交给前端替换原题
        return {
            "questionId": config["questionId"],
            "type": config["type"],
            "status": "incompatible",
            "reason": reason.strip(),
            "coveredKwaIds": covered_ids,
            "missingKwaIds": missing_ids
        }

    if covered_set != selected_ids or missing_ids:
        raise ValueError("成功结果必须覆盖全部所选KWA")

    if (
        type(result.get("level")) is not int
        or result["level"] != target_level
    ):
        raise ValueError(
            f"题目{config['questionId']}返回难度与指定难度不一致"
        )

    for field in ("question", "referenceAnswer", "scoringRubric"):
        value = result.get(field)

        if not isinstance(value, str) or not value.strip():
            raise ValueError(f"{field}必须为非空字符串")

    score = result.get("score")

    if type(score) is not int:
        raise ValueError("score必须为整数")

    if config.get("fullScore") is not None:
        if score != config["fullScore"]:
            raise ValueError(
                f"题目{config['questionId']}的score应为{config['fullScore']}，实际返回{score}"
            )
    elif config["type"] == 5:
        if not 8 <= score <= 15:
            raise ValueError("主观题分值必须为8至15")
    elif not 3 <= score <= 5:
        raise ValueError("客观题分值必须为3至5")

    # 根据配置填写KWA名称，避免名称和ID不一致
    result["KWA"] = [
        item.get("kwaName", "")
        for item in config["kwaList"]
    ]

    result["reason"] = ""

    return result


def generate_questions_json(
    client,
    model,
    configs,
    seeds,
    levels,
    max_retries=3
):
    """一次AI请求生成全部题目，每题使用自己的配置。"""
    seeds_formatted = "\n".join(
        [f"- {s}" for s in seeds]
    )

    batch_configs = []

    for config, level in zip(configs, levels):
        batch_configs.append({
            "questionId": config["questionId"],
            "type": config["type"],
            "level": level,
            "fullScore": config.get("fullScore"),
            "selectedKwaIds": config["selectedKwaIds"],
            "kwaList": config["kwaList"]
        })

    configs_str = json.dumps(
        batch_configs,
        ensure_ascii=False,
        indent=2
    )

    objective_count = sum(
        config["type"] in (1, 2, 3, 4)
        for config in configs
    )
    subjective_count = sum(
        config["type"] == 5
        for config in configs
    )

    prompt = f"""你是一位计算机教学命题专家。请**严格围绕**下面每道题提供的 KWA（知识-能力）组合命题，并给出满分的参考答案以及相应的评分标准。种子题目仅作题型和难度参考。

# 本次命题配置（每道题必须围绕自己的KWA列表，不得偏离）
{configs_str}

# 种子题目（仅参考题型格式和难度分布，不参考内容领域）
{seeds_formatted}

# 本次共配置{len(configs)}道题，其中客观题{objective_count}道，主观题{subjective_count}道。
请严格按照每道题的独立配置处理，每份配置返回一条结果。
某题无法生成时仍需返回该题的失败说明，不能省略该题结果。

# 命题规则
1. **主题约束**：
   每道题必须围绕该题配置中的全部KWA命题，不得随机只选择其中一部分，不得使用该题列表外的知识点。
   所选KWA的知识和能力要求都应在题目及参考答案中得到实际体现，仅提及名称不算覆盖。
   不得混用不同题目的KWA配置。

2. **难度与题型分配**：
   - 难度1（基础概念）：约占40％
   - 难度2（综合分析）：约占40％
   - 难度3（原理应用）：约占20％
   上述为整批题目的目标难度分布。
   各题level已在配置中指定，小题量时比例允许取整，各题必须使用指定level。

3. **题型说明**：
   - type=1 **单选题**：4个选项(A/B/C/D)，只有一个正确答案，题干中列出选项
   - type=2 **多选题**：4个以上选项，至少2个正确答案，题干中列出选项
   - type=3 **判断题**：题干为陈述句，要求判断正确或错误
   - type=4 **填空题**：题干中留空(用______表示)，要求填入关键词或计算结果
   - type=5 **简答题**：问法需灵活多变（简答、分析、设计等），不设选项

4. **客观题**指type=1/2/3/4，**主观题**指type=5。
   每题必须使用该题配置指定的type，不得自行改变题型。

5. **语言风格**：严谨、专业，符合高校考试规范。

6. **无法组合处理**：
   如果某题无法在指定题型和难度下，将全部所选KWA合理包含在同一道题中，
   只将该题返回为status="incompatible"，说明原因，其他题照常生成。
   不得擅自减少KWA、改变题型、拆分成多道题，
   或将互不相关的题目机械拼接成一道题。

# 输出要求
1. **严格JSON格式**：
   必须严格以JSON数组格式输出，不得包含任何Markdown代码块标识或解释文字。
   数组必须包含{len(configs)}条结果。
   每个配置中的questionId必须恰好出现一次，不得增加、删除或修改编号。

2. **字段规格**：
   - `questionId`：题目编号，必须与对应配置完全一致，使用字符串。
   - `status`："success"表示成功；"incompatible"表示无法在一道题中合理覆盖全部所选KWA。
   - `question`：题目文本内容，选择题和判断题需在题干中包含选项。
   - `level`：难度分级，必须为该题配置指定的整数。
   - `type`：题型标签，必须为该题配置指定的整数。
   - `score`：题目分值，使用整数。如果该题配置了 fullScore，必须严格等于 fullScore，参考答案和评分标准也必须按此满分制定；未配置 fullScore 时，客观题3-5分，主观题8-15分。
   - `KWA`：字符串数组，成功时列出本题全部KWA名称。
   - `referenceAnswer`：字符串，参考答案，给出会被评判为满分的答案。
   - `scoringRubric`：字符串，评分标准。
     客观题说明什么答案得100%、什么答案得0%，客观题只有可能满分或零分。
     主观题说明各得分要求，不要直接输出各得分点给多少具体分数，
     而是输出各得分点占总分的百分比，各得分点占比合计100%。
   - `coveredKwaIds`：字符串数组，本题实际覆盖的KWA ID，只能使用该题提供的kwaId。
   - `missingKwaIds`：字符串数组，本题未覆盖的KWA ID，只能使用该题提供的kwaId。
   - `reason`：无法组合的原因，成功时为空字符串。

3. **覆盖信息要求**：
   - coveredKwaIds和missingKwaIds不能重复或重叠，
     合并后必须恰好等于对应题目的全部selectedKwaIds。
   - status="success"时，coveredKwaIds必须包含全部所选KWA ID，
     missingKwaIds必须为空数组。
   - status="incompatible"时，reason必须说明原因，
     missingKwaIds不能为空。
   - 不得将未实际考查的KWA报告为已覆盖。

4. **JSON结构示例**：
   该示例仅展示格式，不对数据起到任何其他参考作用。
   实际必须使用本次配置中的编号、题型、难度和KWA。
[
    {{
        "questionId": "01",
        "status": "success",
        "question": "学生和课程之间的联系类型是（）\\nA. 一对一  B. 一对多  C. 多对多  D. 无关联",
        "level": 1,
        "type": 1,
        "score": 3,
        "KWA": ["数据库-基础知识"],
        "referenceAnswer": "C",
        "scoringRubric": "选C得100%，其他选项得0%",
        "coveredKwaIds": ["示例KWA_ID"],
        "missingKwaIds": [],
        "reason": ""
    }},
    {{
        "questionId": "02",
        "type": 5,
        "status": "incompatible",
        "coveredKwaIds": [],
        "missingKwaIds": ["另一示例KWA_ID"],
        "reason": "具体说明本题为何无法在同一道题中合理覆盖全部所选KWA"
    }}
]
"""

    last_failure = "整批请求或结果校验失败"

    for attempt in range(max_retries):
        try:
            print(
                f"正在进行第{attempt + 1}次整批AI出题请求，"
                f"共{len(configs)}道题...",
                flush=True
            )

            retry_hint = ""

            if attempt > 0:
                retry_hint = (
                    "\n上一次返回未通过校验，请重新生成完整数组。"
                    f"具体错误：{last_failure}。"
                    "检查题目数量、编号、题型、满分、难度及KWA覆盖信息；"
                    "已配置fullScore的题目，score必须严格等于该值。"
                )

            response = client.chat.completions.create(
                temperature=1,
                top_p=1,
                max_tokens=16384,
                frequency_penalty=0,
                presence_penalty=0,
                model=model,
                messages=[
                    {
                        "role": "system",
                        "content": "你是一个只输出JSON格式数据的命题助手。"
                    },
                    {
                        "role": "user",
                        "content": prompt + retry_hint
                    }
                ]
            )

            if not response.choices:
                raise ValueError("AI没有返回候选结果")

            choice = response.choices[0]

            if choice.finish_reason == "length":
                raise ValueError(
                    "整批输出被截断，请减少题数或调整输出上限"
                )

            content = choice.message.content

            print("================AI返回================")
            print(content)
            print("====================================")

            results = parse_ai_json(content)

            if not isinstance(results, list):
                raise ValueError("AI必须返回JSON数组")

            if len(results) != len(configs):
                raise ValueError("返回结果数量与配置数量不一致")

            expected_ids = {
                config["questionId"]
                for config in configs
            }

            result_by_id = {}

            for item in results:
                if not isinstance(item, dict):
                    raise ValueError("每条结果必须为JSON对象")

                question_id = item.get("questionId")

                if not isinstance(question_id, str):
                    raise ValueError("questionId必须为字符串")

                if question_id not in expected_ids:
                    raise ValueError(
                        f"返回了未知题目编号：{question_id}"
                    )

                if question_id in result_by_id:
                    raise ValueError(
                        f"返回了重复题目编号：{question_id}"
                    )

                result_by_id[question_id] = item

            validated_results = []

            # 按原配置顺序排列，不依赖模型返回顺序
            for config, level in zip(configs, levels):
                validated_results.append(
                    validate_result(
                        result_by_id[config["questionId"]],
                        config,
                        level
                    )
                )

            return validated_results

        except Exception as e:
            if isinstance(e, ValueError):
                # 记录格式或字段校验错误，不记录API密钥等配置
                last_failure = str(e)
                detail = last_failure
            else:
                last_failure = "模型请求异常，请检查接口或稍后重试"
                detail = connection_details(e)

            print(
                f"整批出题第{attempt + 1}次失败：{detail}",
                file=sys.stderr,
                flush=True
            )

            if attempt + 1 < max_retries:
                sleep(2)

    # 整批请求或校验连续失败，为每道题返回技术失败状态
    return [
        {
            "questionId": config["questionId"],
            "type": config["type"],
            "status": "error",
            "coveredKwaIds": [],
            "missingKwaIds": config["selectedKwaIds"],
            "reason": (
                f"整批请求或结果校验连续失败：{last_failure}"
            )
        }
        for config in configs
    ]


def main():
    # 1. 路径配置，与Java结果文件路径一致
    base_dir = "smarttt-exam/src/main/resources/python"
    input_dir = os.path.join(base_dir, "inputFiles")
    output_dir = os.path.join(base_dir, "outputFiles")
    tmp_dir = os.path.join(output_dir, "tmp")

    try:
        # 2. 自动创建目录
        for folder in [input_dir, output_dir, tmp_dir]:
            os.makedirs(folder, exist_ok=True)

        # 3. 接收参数
        # sys.argv[1]：Java生成的参数JSON文件路径
        # sys.argv[2]：输出文件名前缀
        if len(sys.argv) < 2:
            raise ValueError("未接收到参数文件路径")

        json_file_path = sys.argv[1]
        output_name = (
            sys.argv[2]
            if len(sys.argv) > 2
            else "newQuestion"
        )

        if not re.fullmatch(r"[A-Za-z0-9_-]+", output_name):
            raise ValueError("输出文件名前缀不合法")

        print(
            f"脚本启动成功，参数文件：{json_file_path}，"
            f"输出前缀：{output_name}",
            flush=True
        )

        # 4. 读取并校验逐题配置
        with open(json_file_path, "r", encoding="utf-8") as f:
            kwa_data = json.load(f)

        configs = validate_configs(kwa_data)

        print(
            f"共解析到{len(configs)}道题的独立配置",
            flush=True
        )

    except (OSError, ValueError, TypeError, KeyError) as e:
        print(
            f"读取或校验题目参数失败：{e}",
            file=sys.stderr,
            flush=True
        )
        return 1

    try:
        # 5. 初始化客户端
        api_key = kwa_data.get("apiKey", "")
        api_url = kwa_data.get("apiUrl", "")
        model = kwa_data.get("model", "qwen3-235b")

        if not isinstance(api_key, str) or not api_key.strip():
            raise ValueError("未配置API密钥")

        if not isinstance(api_url, str) or not api_url.strip():
            raise ValueError("未配置API地址")

        if not isinstance(model, str) or not model.strip():
            raise ValueError("未配置模型名称")

        client = OpenAI(
            api_key=api_key,
            base_url=api_url,
            http_client=httpx.Client(trust_env=False),
            timeout=120.0,
            max_retries=0
        )

        # 加载种子题目
        seed_path = os.path.join(
            input_dir,
            "种子题目.xlsx"
        )

        if not os.path.isfile(seed_path):
            raise ValueError(
                f"找不到种子题目文件：{seed_path}"
            )

        seed_df = pd.read_excel(seed_path)

        if "question" not in seed_df.columns:
            raise ValueError("种子题目文件缺少question列")

        seed_questions = [
            str(value).strip()
            for value in seed_df["question"].dropna()
            if str(value).strip()
        ]

        # 6. 一次请求生成全部题目
        levels = allocate_levels(len(configs))

        current_seeds = random.sample(
            seed_questions,
            min(3, len(seed_questions))
        )

        print(
            "正在连接大模型，一次生成全部题目...",
            flush=True
        )

        start_time = time.time()

        results = generate_questions_json(
            client=client,
            model=model,
            configs=configs,
            seeds=current_seeds,
            levels=levels
        )

        for result in results:
            print(
                f"题目{result['questionId']}处理完成，"
                f"状态：{result['status']}",
                flush=True
            )

        # 7. 保存JSON，Java从此读取
        json_path = os.path.join(
            output_dir,
            f"{output_name}.json"
        )

        temp_path = json_path + ".tmp"

        try:
            with open(temp_path, "w", encoding="utf-8") as f:
                json.dump(
                    results,
                    f,
                    ensure_ascii=False,
                    indent=2
                )

            # 完整写入后再替换正式文件
            os.replace(temp_path, json_path)

        finally:
            if os.path.exists(temp_path):
                os.remove(temp_path)

        print(
            f"JSON已保存至：{json_path}",
            flush=True
        )

        # 8. 保存Excel备份
        try:
            excel_path = os.path.join(
                output_dir,
                f"{output_name}.xlsx"
            )

            excel_rows = []

            for result in results:
                row = {}

                for key, value in result.items():
                    row[key] = (
                        json.dumps(
                            value,
                            ensure_ascii=False
                        )
                        if isinstance(value, (list, dict))
                        else value
                    )

                excel_rows.append(row)

            pd.DataFrame(excel_rows).to_excel(
                excel_path,
                index=False
            )

            print(
                f"Excel备份已保存至：{excel_path}",
                flush=True
            )

        except Exception as e:
            print(
                f"Excel备份失败，JSON已正常生成："
                f"{type(e).__name__}",
                flush=True
            )

        success_count = sum(
            item["status"] == "success"
            for item in results
        )

        incompatible_count = sum(
            item["status"] == "incompatible"
            for item in results
        )

        error_count = sum(
            item["status"] == "error"
            for item in results
        )

        print(
            f"任务处理完成：成功{success_count}题，"
            f"无法组合{incompatible_count}题，"
            f"请求或校验失败{error_count}题，"
            f"耗时{time.time() - start_time:.1f}秒",
            flush=True
        )

        # 结果文件完整写入，脚本执行完成。
        # 各题是否生成成功，由status交给前端判断。
        return 0

    except Exception as e:
        if isinstance(e, (ValueError, OSError)):
            detail = str(e)
        else:
            detail = connection_details(e)

        print(
            f"脚本运行失败：{detail}",
            file=sys.stderr,
            flush=True
        )
        return 1


if __name__ == "__main__":
    sys.exit(main())