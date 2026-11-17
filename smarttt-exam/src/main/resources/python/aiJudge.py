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
import io

# 强制标准输出使用 utf-8
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', write_through=True)
sys.stderr = io.TextIOWrapper(sys.stderr.buffer, encoding='utf-8', write_through=True)


def aiJudge_json(client, content_in, max_retries=3):
    """调用 AI 判题"""


    prompt = f"""你是一位客观的判题专家。请分析下面问题的作答是否正确，并给出评分。


# 判题规则

1. **判分标准**：
    - type=1 **单选题**：只有一个正确答案，正确得满分，错选为0分
    - type=2 **多选题**：完全正确得满分，多选漏选视为错选得0分
    - type=3 **判断题**：判断正确给满分，错误给0分
    - type=4 **填空题**：正确得满分，不正确得0分。答案说法可能不唯一，请自行判断。
    - type=5 **简答题**：得分范围为0分至满分范围内任意整数。请设置合适的得分点，并为得分点分配合理的分数，给该题打分。
2. **保证公平**：对于同一道题，请务必所有对作答得评分标准保持一致。
3. **语言风格**：严谨、专业，符合高校考试规范。
4. **给分说明**：需要参考给入的参考答案以及评分的标准说明（若不为空）给分，若为空则自行判断。

#输入格式

1.**字段规格**:
      - `questions`: 问题列表。
      - `questionId`: 问题id。
      - `question`: 题目。
      - `type`: 类型。
      - `fullScore`: 该题满分分数。
      - `referenceAnswer`: 参考答案（若为空请自行判断）
      - `scoringRubric`: 评分标准（若为空请自行判断）
      - `students`: 学生作答列表。
      - `studentId`:学生id。
      - `answers`:作答列表。
      - `questionId`:该问题id。
      - `answer`:该学生对该问题的作答。

2.**JSON格式示例**:
{{
    "questions":[
        {{
            "questionId":"01",
            "question":"学生和课程之间的联系类型是（）\\nA. 一对一  B. 一对多  C. 多对多  D. 无关联",
            "type":1,
            "fullScore":5,
            "referenceAnswer":'C',
            "scoringRubric":"选C为满分，其他选项为0分"
        }},
        {{
            "questionId":"02",
            "question":"以下哪些是数据库的ACID特性（）\\nA. 原子性  B. 一致性  C. 隔离性  D. 持久性  E. 分布性",
            "type":2,
            "fullScore":5,
            "referenceAnswer":'ABCD',
            "scoringRubric":"答案为ABCD为满分，其他组合为0分"
        }}
    ],
    "students":[
        {{
            "studentId":"0001",
            "answers":[
                {{
                    "questionId":"0001",
                    "answer":"C"
                }},
                {{
                     "questionId":"0002",
                     "answer":"ABCDE"
                }}
            ]
        }},
        {{
            "studentId":"0002",
            "answers":[
                {{
                    "questionId":"01",
                    "answer":"D"
                }},
                {{
                     "questionId":"02",
                     "answer":"ABCD"
                }}
            ]
        }}
    ]
}}

# 输出要求
1. **严格 JSON 格式**：必须严格以 JSON 数组格式输出，不得包含任何 Markdown 代码块标识或解释文字。
2. **字段规格**：
    - `studentId`: 学生id。
    - `scores`: 分数集合，里面包含了该学生各题目及其得分
    - `questionId`: 题目id。
    - `score`: 得分。
3. **JSON 结构示例**：
[
  {{
    "studentId": "0001",
    "scores": [
        {{
            "questionId": 01,
            "score":5
        }},
        {{
            "questionId": 02,
            "score":0
        }}
    ]
  }},
  {{
    "studentId": "0002",
        "scores": [
            {{
                "questionId": 01,
                "score":0
            }},
            {{
                "questionId": 02,
                "score":5
            }}
        ]
  }}
]
"""

    for attempt in range(max_retries):
        try:
            print(f"正在进行第 {attempt + 1} 次 AI 请求...")
            response = client.chat.completions.create(
                temperature=0.1,
                top_p=1,
                max_tokens=16384,
                frequency_penalty=0,
                presence_penalty=0,
                model=model,
                messages=[
                    {"role": "system", "content": prompt},
                    {"role": "user", "content": content_in}
                ]
            )
            content = response.choices[0].message.content
            # 兼容处理：剔除思考过程和 Markdown 标签
            content = re.sub(r"<think>.*?</think>", "", content, flags=re.DOTALL).strip()
            content = re.sub(r"```json\s*|```\s*", "", content).strip()

            # 多策略解析AI返回的JSON（AI经常产出不合法的转义符）
            for parse_attempt in range(3):
                try:
                    return json.loads(content)
                except json.JSONDecodeError:
                    if parse_attempt == 0:
                        # 策略1: 修复\后跟非法字符（包括\u后非4位hex）
                        content = re.sub(r'\\(?!["\\/bfnrtu])', r'\\\\', content)
                        content = re.sub(r'(\\u[0-9a-fA-F]{0,3})([^0-9a-fA-F]|$)', r'\\\\u\1\2', content)
                    elif parse_attempt == 1:
                        # 策略2: 把所有\都双写
                        content = content.replace('\\', '\\\\')
                        content = content.replace('\\\\"', '\\"').replace('\\\\/', '\\/')
                        content = content.replace('\\\\n', '\\n').replace('\\\\t', '\\t')
                        content = content.replace('\\\\r', '\\r')
            return None
        except Exception as e:
            print(f"尝试失败 (重试中...): {str(e) if isinstance(e, ValueError) else connection_details(e)}", file=sys.stderr)
            sleep(2)
    return None


if __name__ == "__main__":
    # 1. 路径配置
    base_dir = "smarttt-exam/src/main/resources/python"
    output_dir = os.path.join(base_dir, "outputFiles")
    tmp_dir = os.path.join(output_dir, "tmp")

    # 2. 自动创建目录
    for folder in [output_dir, tmp_dir]:
        if not os.path.exists(folder):
            os.makedirs(folder)
            print(f"已创建目录: {folder}")

    # 3. 参数接收
    # sys.argv[1] = Java生成的判题JSON文件路径
    # sys.argv[2] = 输出文件名（可选）
    if len(sys.argv) < 2:
        print("错误: 未接收到判题参数文件路径", file=sys.stderr)
        sys.exit(1)

    json_file_path = sys.argv[1]
    output_name = sys.argv[2] if len(sys.argv) > 2 else "aiJudgeResult"

    print(
        f"脚本启动成功，判题文件: {json_file_path}, "
        f"输出前缀: {output_name}"
    )

    # 4. 读取Java传入的判题JSON
    try:
        with open(json_file_path, 'r', encoding='utf-8') as f:
            input_data = json.load(f)

        # 获取题目列表和学生作答列表
        questions = input_data.get("questions", [])
        students = input_data.get("students", [])

        print(
            f"判题数据解析成功："
            f"题目数量={len(questions)}，"
            f"学生数量={len(students)}"
        )

    except json.JSONDecodeError as e:
        print(f"解析判题JSON失败: {e}", file=sys.stderr)
        sys.exit(1)

    except Exception as e:
        print(f"读取判题数据失败: {e}", file=sys.stderr)
        sys.exit(1)

    # 5. 初始化 OpenAI 客户端（配置由Java端传入）
    api_key = input_data.get("apiKey", "")
    api_url = input_data.get("apiUrl", "")
    model = input_data.get("model", "qwen3-235b")

    client = OpenAI(
        api_key=api_key,
        base_url=api_url,
        http_client=httpx.Client(trust_env=False),
    )

    print(f"LLM配置: url={api_url}, model={model}")

    try:
        # 6. 整理需要提交给AI的判题数据
        judge_data = {
            "questions": questions,
            "students": students
        }

        # 转换成JSON字符串，作为content_in提交给AI
        content_in = json.dumps(
            judge_data,
            ensure_ascii=False
        )

        print("正在连接大模型进行AI判题...")
        start_time = time.time()

        # 7. 执行AI判题
        results = aiJudge_json(
            client,
            content_in
        )

        duration = time.time() - start_time

        # 8. 保存AI判题结果
        if results and isinstance(results, list):

            print(
                f"AI判题完成，共返回 {len(results)} 名学生的判题结果，"
                f"耗时 {duration:.1f} 秒"
            )

            # 保存为JSON
            # Java之后从这个文件读取判题结果
            json_path = os.path.join(
                output_dir,
                f"{output_name}.json"
            )

            with open(json_path, 'w', encoding='utf-8') as f:
                json.dump(
                    results,
                    f,
                    ensure_ascii=False,
                    indent=2
                )

            print(f"判题JSON已保存至: {json_path}")
            print("AI判题脚本任务执行成功。")

            sys.exit(0)

        else:
            print(
                "解析失败: AI返回内容不符合JSON列表要求。",
                file=sys.stderr
            )
            sys.exit(1)

    except Exception as e:
        print(
            f"AI判题脚本运行中发生异常: {e}",
            file=sys.stderr
        )
        sys.exit(1)