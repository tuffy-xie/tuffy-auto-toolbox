"""Rebuilds the pinned board issue from the labels of all other issues. Run by .github/workflows/issue-board.yml."""
import json
import os
import urllib.request
from datetime import datetime, timedelta

REPO, TOKEN = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_TOKEN"]
BOARD, DOING, VERIFY = "看板", "处理中", "待真机验证"
LEVELS = ["P0", "P1", "P2", "P3"]


def api(method, path, body=None):
    req = urllib.request.Request(
        f"https://api.github.com/repos/{REPO}/{path}", method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Authorization": f"Bearer {TOKEN}", "Accept": "application/vnd.github+json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def labels(issue):
    return {x["name"] for x in issue["labels"]}


def level(issue):
    return next((x for x in LEVELS if x in labels(issue)), "未分级")


def link(issue):
    return f"[{issue['title']}](https://github.com/{REPO}/issues/{issue['number']}) #{issue['number']}"


def solved_on(issue):
    at = datetime.fromisoformat(issue["closed_at"].replace("Z", "+00:00"))
    return (at + timedelta(hours=9)).strftime("%m-%d")


def rows(issues):
    order = LEVELS + ["未分级"]
    issues = sorted(issues, key=lambda i: (order.index(level(i)), i["number"]))
    return "\n".join(f"- **{level(i)}** {link(i)}" for i in issues) or "- 无"


def render(issues):
    opened = [i for i in issues if i["state"] == "open"]
    doing = [i for i in opened if DOING in labels(i)]
    verify = [i for i in opened if VERIFY in labels(i) and i not in doing]
    todo = [i for i in opened if i not in doing and i not in verify]
    closed = sorted((i for i in issues if i["state"] == "closed"), key=lambda i: i["closed_at"], reverse=True)[:10]
    return "\n\n".join([
        "自动生成，不要手改。改 Issue 的标签，这里会跟着变。",
        "## 正在处理\n" + rows(doing),
        "## 待处理（从上往下做）\n" + rows(todo),
        "## 已修复，等真机验证\n" + rows(verify),
        "## 最近彻底解决\n" + ("\n".join(f"- {solved_on(i)} {link(i)}" for i in closed) or "- 无"),
        f"[全部已解决](https://github.com/{REPO}/issues?q=is%3Aissue+is%3Aclosed)：每张都写着根因、解决办法、提交和真机结果，可直接搜索。",
        "P0 今天的业务停了或账号有风险 · P1 会漏任务、漏奖励 · P2 能完成但慢或要多试 · P3 整理与改进",
    ])


def main():
    issues, page = [], 1
    while True:
        batch = api("GET", f"issues?state=all&per_page=100&page={page}")
        issues += [i for i in batch if "pull_request" not in i]
        if len(batch) < 100:
            break
        page += 1
    board = next(i for i in issues if BOARD in labels(i))
    api("PATCH", f"issues/{board['number']}", {"body": render([i for i in issues if i is not board])})


if __name__ == "__main__":
    main()