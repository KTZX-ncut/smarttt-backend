import re
import math
import random
import json
import sys
import os
import time
from time import sleep

from openai import OpenAI
import httpx
import pandas as pd
from llm_network_diagnostics import connection_details


# 强制标准输出使用UTF-8
for stream in (sys.stdout, sys.stderr):
    if hasattr(stream, "reconfigure"):
        stream.reconfigure(
            encoding="utf-8",
            write_through=True
        )


def validate_input(input_data):
    """校验题目、学生及其编号。"""
    if not isinstance(input_data, dict):
        raise ValueError("输入必须为JSON对象")

    questions = input_data.get("questions")
    students = input_data.get("students")

    if not isinstance(questions, list) or not questions:
        raise ValueError("questions必须为非空数组")

    if not isinstance(students, list) or not students:
        raise ValueError("students必须为非空数组")

    question_ids = set()
    normalized_questions = []

    for index, question in enumerate(questions):
        if not isinstance(question, dict):
            raise ValueError(f"第{index + 1}道题必须为对象")

        question_id = question.get("questionId")

        if not isinstance(question_id, str) or not question_id.strip():
            raise ValueError("questionId必须为非空字符串")

        if question_id in question_ids:
            raise ValueError(f"题目编号重复：{question_id}")

        question_ids.add(question_id)

        question_type = question.get("type")

        if (
            type(question_type) is not int
            or question_type not in (1, 2, 3, 4, 5)
        ):
            raise ValueError(
                f"题目{question_id}的type必须为1至5的整数"
            )

        content = question.get("question")

        if not isinstance(content, str) or not content.strip():
            raise ValueError(f"题目{question_id}内容不能为空")

        normalized_question = dict(question)

        # 兼容前端或Java使用的两种标答字段名
        reference_answer = (
            question.get("referenceAnswer")
            or question.get("standardAnswer")
            or ""
        )

        if not isinstance(reference_answer, str):
            raise ValueError(
                f"题目{question_id}的参考答案必须为字符串"
            )

        scoring_rubric = question.get("scoringRubric") or ""

        if not isinstance(scoring_rubric, str):
            raise ValueError(
                f"题目{question_id}的评分标准必须为字符串"
            )

        normalized_question["referenceAnswer"] = reference_answer
        normalized_question["scoringRubric"] = scoring_rubric

        # 不向模型重复传递同一份参考答案
        normalized_question.pop("standardAnswer", None)

        normalized_questions.append(normalized_question)

    student_ids = set()

    for student in students:
        if not isinstance(student, dict):
            raise ValueError("每名学生必须为对象")

        student_id = student.get("studentId")

        if not isinstance(student_id, str) or not student_id.strip():
            raise ValueError("studentId必须为非空字符串")

        if student_id in student_ids:
            raise ValueError(f"学生编号重复：{student_id}")

        student_ids.add(student_id)

    return normalized_questions, students


def prepare_history_students(students, questions):
    """使用后端查询的历史表现；不生成随机水平，分别使用实得分与总分数值。"""
    required_kwa = set()
    for question in questions:
        ids = question.get("selectedKwaIds")
        if not isinstance(ids, list) or not ids or any(not isinstance(i, str) or not i for i in ids):
            raise ValueError("每道题必须携带selectedKwaIds")
        required_kwa.update(ids)
    result = []
    for student in students:
        history = student.get("knowledgeHistory")
        if not isinstance(history, list):
            raise ValueError("缺少后端查询的学生KWA历史表现")
        seen = set()
        for entry in history:
            if not isinstance(entry, dict):
                raise ValueError("KWA历史表现格式无效")
            kwa_id = entry.get("kwaId")
            if kwa_id not in required_kwa or kwa_id in seen:
                raise ValueError("KWA历史表现包含无关或重复知识点")
            seen.add(kwa_id)
            earned, total = (entry.get(k) for k in ("earnedScore", "totalScore"))
            if any(type(v) is not int for v in (earned, total)):
                raise ValueError("KWA实得分与总分必须为整数")
            if earned < 0 or total < 0 or earned > total:
                raise ValueError("KWA实得分与总分范围无效")
        if seen != required_kwa:
            raise ValueError("学生KWA历史表现不完整")
        result.append({"studentId": student["studentId"], "knowledgeHistory": history})
    return result


def parse_ai_json(content):
    """去掉思考过程和外层Markdown，再解析JSON。"""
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

    content = re.sub(
        r"\s*```\Z",
        "",
        content
    ).strip()

    # 不批量改写反斜杠，避免破坏答案中的代码和公式。
    # JSON格式错误时由外层重新请求。
    return json.loads(content)


def validate_results(results, questions, students):
    """校验每名学生、每道题是否完整返回，允许空答。"""
    if not isinstance(results, list):
        raise ValueError("AI返回结果必须为JSON数组")

    if len(results) != len(students):
        raise ValueError("返回学生数量与输入不一致")

    expected_student_ids = {
        student["studentId"]
        for student in students
    }

    expected_question_ids = {
        question["questionId"]
        for question in questions
    }

    result_by_student = {}

    for student_result in results:
        if not isinstance(student_result, dict):
            raise ValueError("学生结果必须为JSON对象")

        student_id = student_result.get("studentId")

        if not isinstance(student_id, str):
            raise ValueError("返回的studentId必须为字符串")

        if student_id not in expected_student_ids:
            raise ValueError(f"返回了未知学生：{student_id}")

        if student_id in result_by_student:
            raise ValueError(f"返回了重复学生：{student_id}")

        answers = student_result.get("answers")

        if not isinstance(answers, list):
            raise ValueError(
                f"学生{student_id}的answers必须为数组"
            )

        if len(answers) != len(questions):
            raise ValueError(
                f"学生{student_id}的作答数量与题目数量不一致"
            )

        answer_by_question = {}

        for answer_item in answers:
            if not isinstance(answer_item, dict):
                raise ValueError("每条作答必须为JSON对象")

            question_id = answer_item.get("questionId")

            if not isinstance(question_id, str):
                raise ValueError("返回的questionId必须为字符串")

            if question_id not in expected_question_ids:
                raise ValueError(
                    f"学生{student_id}返回了未知题目：{question_id}"
                )

            if question_id in answer_by_question:
                raise ValueError(
                    f"学生{student_id}重复回答题目：{question_id}"
                )

            answer = answer_item.get("answer")

            # 空字符串是合法的“未作答”，不能因此重试。
            if not isinstance(answer, str):
                raise ValueError(
                    f"学生{student_id}题目{question_id}"
                    "的answer必须为字符串，空答请使用空字符串"
                )

            answer_by_question[question_id] = answer

        result_by_student[student_id] = answer_by_question

    # 按输入学生、题目的顺序整理，只返回约定字段
    normalized_results = []

    for student in students:
        student_id = student["studentId"]
        answer_by_question = result_by_student[student_id]

        normalized_results.append({
            "studentId": student_id,
            "answers": [
                {
                    "questionId": question["questionId"],
                    "answer": answer_by_question[
                        question["questionId"]
                    ]
                }
                for question in questions
            ]
        })

    return normalized_results


def load_answer_style_examples(questions):
    """从真实作答库为本次简答题作答抽取风格示例。"""
    if not any(question.get("type") == 5 for question in questions):
        return []

    seed_path = os.path.join(os.path.dirname(__file__), "inputFiles", "种子作答.xlsx")
    seeds = pd.read_excel(seed_path, sheet_name="作答", keep_default_na=False)
    required = {"question", "answer", "score", "full_score"}
    if not required.issubset(seeds.columns):
        raise ValueError("种子作答文件缺少题目、作答或分值字段")

    def normalized(value):
        return re.sub(r"\s+", "", value)

    current_questions = {normalized(question["question"]) for question in questions}
    examples = []
    seen = set()
    for row in seeds.itertuples(index=False):
        if not isinstance(row.question, str) or not isinstance(row.answer, str):
            continue
        question_key = normalized(row.question)
        answer_key = normalized(row.answer)
        key = (question_key, answer_key)
        if not question_key or question_key in current_questions or not answer_key or key in seen:
            continue
        seen.add(key)
        examples.append((row.score / row.full_score, question_key, {
            "question": row.question.strip(),
            "answer": row.answer.strip(),
        }))

    random.shuffle(examples)
    selected = []
    used_questions = set()
    for lower, upper in ((0, 0.4), (0.4, 0.9), (0.9, 1.01)):
        for ratio, question_key, example in examples:
            if lower <= ratio < upper and question_key not in used_questions:
                selected.append(example)
                used_questions.add(question_key)
                break
    random.shuffle(selected)
    return selected


def generateAnswer_json(
    client,
    model,
    questions,
    students,
    max_retries=3
):
    """一次请求模拟全部学生对全部题目的作答。"""
    prompt = """你是一名正在参加高校考试的学生。请根据题目以及数据库提供的每名学生在相关KWA下的历史成绩，分别模拟学生作答。

# 真人作答风格示例

输入中的styleExamples来自其他学生的旧题作答，只用于参考简答题的篇幅、用词和书写习惯。
先看示例如何直接作答、怎样写必要步骤，再根据当前学生的KWA历史和本次题目决定答案内容及完整程度。
示例可能有遗漏或错误，请勿照搬其中的结论、错别字或知识错误。只输出本次学生提交的答案。

# 作答规则

1. **作答要求**：
   - type=1 **单选题**：选择一个你认为正确的选项，只输出选项字母，例如"A"。
   - type=2 **多选题**：选择你认为正确的选项，只输出选项字母，例如"ABCD"。
   - type=3 **判断题**：根据题目进行判断，回答"正确"或"错误"。
   - type=4 **填空题**：只填写需要填入的内容。
   - type=5 **简答题**：根据题目进行文字作答，符合高校学生考试作答习惯。
   - 完全不会时允许answer为空字符串""，但必须保留对应题目的记录。

2. **模拟学生作答**：
   - 请模拟普通高校学生真实的考试作答，不要写成教师讲解、教材说明或标准答案。
   - 不输出评分、能力标签、模拟计划或自我评价，只输出最终作答内容。
   - 参考答案和评分标准是模拟器参考资料，不代表每名学生都知道这些内容。
   - 不得让所有学生都照着参考答案完整作答。

   **根据历史表现作答**：
   - 每道题的selectedKwaIds表示该题关联的KWA；学生的knowledgeHistory按kwaId提供对应历史成绩。
   - 只能使用该学生、该题涉及KWA的历史表现，不要拿其他学生或不相关知识点的成绩替代。
   - 每个KWA分别提供earnedScore（累计实得分）和totalScore（累计总分）。
   - 例如“排序：earnedScore为5，totalScore为10”表示该KWA累计实得5分、总分10分。
   - 每个KWA的batches按时间从早到晚排列，每条包含一次已判卷AI作答批次的UTC时间answerTime、实得分earnedScore、总分totalScore和题数answerCount。
   - 历史批次可能使用模拟时间来排列，只参考批次先后，不用时间间隔推断遗忘。可比较同一KWA各批次的得分比例；结合题数和题目差异理解近期变化。空数组表示没有带时间的批次，仍可参考累计得分；累计总分为0表示没有评分证据。
   - 历史分数仅是参考依据，不是本题目标分数；结合题目难度和涉及知识点模拟回答，不机械凑分。
   - 同一学生在不同KWA上的表现可以不同，不再分配固定全局水平或随机水平。
   - 一题涉及多个KWA时分别参考对应分数，不将各KWA分数简单叠加。
   - 先把题目分成可独立作答的要点（如概念、执行步骤、结果、推导），判断每个要点需要哪个 KWA。针对每名学生分别决定会写到哪一步，再写答案。
   - 有足够历史证据时，用同一 KWA 的得分率校准要点掌握程度。低于约 35% 时，优先表现为只记得片段、把条件或步骤混淆、卡在中间；不默认整题空答。约 35%–70% 时，通常能答对核心概念或基本步骤，但在需要推导、边界判断或迁移应用时可遗漏一个关键要点，或给出与知识缺口一致的错误步骤。更高时可以答得更完整，但仍结合题目难度与近期表现。比例区间只用于校准，不是本题的分数目标。
   - 历史总分为 0 或只有少量低分值记录时，避免根据一个比例强行推断水平。多 KWA 题要让强项和弱项分别体现在对应步骤中；强项正确不意味着弱项也正确。
   - 提交前检查同一道题的回答。若历史证据显示不同学生掌握程度差异明显，答案也应在实质要点上有区别。尤其避免只有一人空答、其余人都写全相同的正确要点。
   - 参考答案只用于识别题目要点。写到学生掌握范围以外时就停下，保留其遗漏或错误，不自动补齐推导、结论或必要条件。
   - 不在答案中提及历史成绩或模拟规则。

   **错误和遗漏的要求**：
   - 错误应体现真实的知识缺口，如概念混淆、条件理解错误、
     计算错误、遗漏必要步骤。
   - 不要主要通过错别字、口语化或更换措辞模拟水平差异。
   - 不要让较弱或一般学生先完整写出标准答案，
     再添加一句无关错误来表示水平不足。
   - 遗漏应是未回答对应内容，而不是仅缩短表达或省略例子。
   - 不要出现一些正常答题中不会出现的内容，比如“这题我不会”、“其他都忘了”这种，遗漏或忘记的知识点应该体现为空白。

   **按题目任务体现差异**：
   - 要求列举：较弱和一般学生不能总是列全。
   - 要求解释：只会名称的学生只写名称，不自动补充正确解释。
   - 要求计算：未掌握的步骤可以算错或停下，
     不要最后自动给出正确结果。
   - 要求设计或分析：较弱和一般学生可以缺少关键方案、
     条件或论证，不要补成完整标准答案。
   - 客观题根据水平和题目难度模拟正确、错选、漏选或空答，
     不要求覆盖连续分数段，也不要求较弱学生每题必错。

3. **题目和学生对应关系**：
   - 必须为输入中的每名学生返回一条结果。
   - 每名学生必须对输入中的每道题返回一条作答记录。
   - studentId、questionId必须与输入完全一致。
   - 不允许增加、删除或修改编号，不允许重复。
   - 空答使用"answer": ""，不能省略记录，不能使用null。

4. **语言风格**：
   - 简答题直接回答问题，通常使用几句话或少量要点。
   - 不重复题目，不加开场白、总结或额外拓展。
   - 答案长度由题目要求和学生实际掌握的内容决定。
   - 题目要求解释、推导或计算步骤时，
     写出该学生实际会写出的内容，不输出额外的模拟分析过程。
   - 不出现“作为AI”“按照较弱水平”等表述。

# 输入字段

- questions：题目列表。
- questionId：题目编号。
- question：题目内容。
- type：题型，1单选、2多选、3判断、4填空、5简答。
- fullScore：题目满分。
- referenceAnswer：参考答案，为空时自行判断。
- scoringRubric：评分标准，为空时自行判断。
- students：学生列表。
- studentId：学生编号。
- selectedKwaIds：题目关联的KWA编号列表。
- knowledgeHistory：后端查询的相关KWA历史成绩汇总。
- earnedScore：该KWA累计实得分，整数。
- totalScore：该KWA累计总分，整数。
- batches：该KWA有时间的已判卷AI作答批次数组，按时间升序排列。

# 输出要求

只输出合法JSON数组，不得包含Markdown代码块或解释文字。
JSON字符串必须使用双引号。
answer必须为字符串，换行、双引号和反斜杠必须正确转义。

输出字段仅包含：
- studentId：学生编号。
- answers：该学生的作答数组。
- questionId：题目编号。
- answer：最终作答内容。

以下仅展示输出结构和不同答案的表达方式，
实际编号、题目内容和学生水平必须以输入为准。
[
    {
        "studentId": "0001",
        "answers": [
            {
                "questionId": "01",
                "answer": "A"
            },
            {
                "questionId": "02",
                "answer": "原子性是事务里的操作要么都完成，要么都不执行。"
            }
        ]
    },
    {
        "studentId": "0002",
        "answers": [
            {
                "questionId": "01",
                "answer": "C"
            },
            {
                "questionId": "02",
                "answer": ""
            }
        ]
    }
]
"""

    answer_data = {
        "styleExamples": load_answer_style_examples(questions),
        "students": students,
        "questions": questions,
    }

    content_in = json.dumps(
        answer_data,
        ensure_ascii=False
    )

    last_error = "未获得有效作答结果"

    for attempt in range(max_retries):
        try:
            print(
                f"正在进行第{attempt + 1}次AI模拟作答请求，"
                f"学生数量={len(students)}，"
                f"题目数量={len(questions)}",
                flush=True
            )

            retry_hint = ""

            if attempt > 0:
                retry_hint = (
                    "\n上次结果未通过格式或编号完整性校验。"
                    "请重新输出完整JSON数组，"
                    "包含所有学生和题目，空答也要保留记录。"
                )

            response = client.chat.completions.create(
                temperature=0.7,
                top_p=1,
                max_tokens=16384,
                frequency_penalty=0,
                presence_penalty=0,
                model=model,
                messages=[
                    {
                        "role": "system",
                        "content": prompt
                    },
                    {
                        "role": "user",
                        "content": content_in + retry_hint
                    }
                ]
            )

            if not response.choices:
                raise ValueError("AI未返回候选结果")

            choice = response.choices[0]

            print(
                "AI结束原因：",
                choice.finish_reason,
                flush=True
            )

            content = choice.message.content

            print("================AI原始返回================")
            print(content, flush=True)
            print("==========================================")

            if choice.finish_reason == "length":
                raise ValueError(
                    "AI输出被截断，请减少单次学生或题目数量，"
                    "或在模型支持范围内调整输出上限"
                )

            results = parse_ai_json(content)

            return validate_results(
                results,
                questions,
                students
            )

        except Exception as e:
            if isinstance(e, ValueError):
                last_error = str(e)
            else:
                # 不打印可能携带敏感配置的完整API异常
                last_error = type(e).__name__

            print(
                f"第{attempt + 1}次模拟作答失败：{last_error}",
                file=sys.stderr,
                flush=True
            )

            if attempt + 1 < max_retries:
                sleep(2)

    raise RuntimeError(
        f"AI模拟作答连续失败：{last_error}"
    )


def main():
    # 1. 路径配置
    base_dir = "smarttt-exam/src/main/resources/python"

    output_dir = os.path.join(
        base_dir,
        "outputFiles"
    )

    tmp_dir = os.path.join(
        output_dir,
        "tmp"
    )

    try:
        for folder in (output_dir, tmp_dir):
            os.makedirs(folder, exist_ok=True)

        # 2. 接收Java传入的参数文件路径
        if len(sys.argv) < 2:
            raise ValueError("未接收到模拟作答参数文件路径")

        json_file_path = sys.argv[1]

        output_name = (
            sys.argv[2]
            if len(sys.argv) > 2
            else "generateAnswerResult"
        )

        if not re.fullmatch(r"[A-Za-z0-9_-]+", output_name):
            raise ValueError("输出文件名前缀不合法")

        print(
            f"实际执行脚本：{os.path.abspath(__file__)}",
            flush=True
        )

        print(
            f"脚本启动成功，模拟作答文件：{json_file_path}，"
            f"输出前缀：{output_name}",
            flush=True
        )

        # 3. 读取并校验输入
        with open(json_file_path, "r", encoding="utf-8") as f:
            input_data = json.load(f)

        questions, students = validate_input(input_data)

        # 4. 校验并保留后端数据库查询的历史成绩，不再分配随机水平。
        simulation_students = prepare_history_students(students, questions)

        print(
            f"数据解析成功："
            f"题目数量={len(questions)}，"
            f"学生数量={len(simulation_students)}",
            flush=True
        )

        # 5. 初始化客户端
        api_key = input_data.get("apiKey", "")
        api_url = input_data.get("apiUrl", "")
        model = input_data.get("model", "qwen3-235b")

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
            max_retries=0
        )

        # 6. 一次请求生成所有学生的全部作答
        start_time = time.time()

        results = generateAnswer_json(
            client=client,
            model=model,
            questions=questions,
            students=simulation_students
        )

        duration = time.time() - start_time

        # 7. 保存JSON，供Java读取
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

            os.replace(temp_path, json_path)

        finally:
            if os.path.exists(temp_path):
                os.remove(temp_path)

        print(
            f"AI模拟作答完成，共返回{len(results)}名学生，"
            f"耗时{duration:.1f}秒",
            flush=True
        )

        print(
            f"模拟作答JSON已保存至：{json_path}",
            flush=True
        )

        print(
            "AI模拟学生作答脚本任务执行成功。",
            flush=True
        )

        return 0

    except Exception as e:
        if isinstance(
            e,
            (ValueError, RuntimeError, OSError)
        ):
            detail = str(e)
        else:
            detail = connection_details(e)

        print(
            f"AI模拟学生作答失败：{detail}",
            file=sys.stderr,
            flush=True
        )

        return 1


if __name__ == "__main__":
    sys.exit(main())