"""Build release notes from the pull requests merged since the previous release.

Reads a JSON list of PRs ({number, title, body}) on stdin and prints Markdown bullets.
Each PR describes itself for users in a "What's new" section of its description (see
.github/pull_request_template.md); a PR without one falls back to its title. The desktop
app shows these bullets in its update banner, so they should say what the person gains.
"""
import json
import re
import sys

HEADING = re.compile(r"^\s*#{1,6}\s*(what'?s new|why update)\b.*$", re.I)
ANY_HEADING = re.compile(r"^\s*#{1,6}\s")
BULLET = re.compile(r"^\s*[*-]\s+(.*\S)\s*$")
RELEASE_TITLE = re.compile(r"^\s*(release|bump)\b.*\d+\.\d+\.\d+", re.I)
PLACEHOLDER = re.compile(r"^(\(|<!--)")
# A PR with nothing users would notice says so, and is left out of the release notes.
NOTHING = re.compile(r"^(none|nothing|n/a|no user-facing changes?)\.?$", re.I)


def bullets(body: str) -> list[str]:
    out, inside = [], False
    for line in (body or "").splitlines():
        if HEADING.match(line):
            inside = True
        elif inside and ANY_HEADING.match(line):
            break
        elif inside:
            m = BULLET.match(line)
            if m and not PLACEHOLDER.match(m.group(1)):
                out.append(m.group(1))
    return out


def opted_out(bullet_list: list[str]) -> bool:
    return bool(bullet_list) and all(NOTHING.match(b.strip()) for b in bullet_list)


def main() -> None:
    prs = sorted(json.load(sys.stdin), key=lambda p: p["number"])
    lines: list[str] = []
    for pr in prs:
        found = bullets(pr.get("body") or "")
        if opted_out(found):
            continue
        if found:
            lines += [f"* {b}" for b in found]
        elif not RELEASE_TITLE.match(pr["title"]):
            lines.append(f"* {pr['title'].strip()}")
    print("\n".join(dict.fromkeys(lines)))  # drop exact duplicates, keep order


if __name__ == "__main__":
    main()
