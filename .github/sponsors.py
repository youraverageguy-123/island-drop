# Writes the public sponsors into the README, between the two "sponsors" marks. Private sponsors are never asked for.
#   GH_TOKEN=... python3 .github/sponsors.py
# sponsors.json holds wishes, by GitHub name: {"octocat": {"name": "Mona", "link": "https://example.com", "first": true, "hide": false}}
import html, json, os, re, subprocess, sys, unicodedata
from urllib.parse import urlsplit

OWNER = "youraverageguy-123"
README = "README.md"
WISHES = ".github/sponsors.json"
START, END = "<!-- sponsors:start -->", "<!-- sponsors:end -->"
MOST = 200                                       # more names than that are counted, not listed
NOBODY = "*Nobody yet. You could be the first.* 💙"
QUERY = """query($owner: String!, $after: String) { user(login: $owner) {
  sponsorshipsAsMaintainer(first: 100, after: $after, activeOnly: false, includePrivate: false, orderBy: {field: CREATED_AT, direction: ASC}) {
    pageInfo { hasNextPage endCursor }
    nodes { sponsorEntity { ... on User { login name } ... on Organization { login name } } } } } }"""


def ask(owner):
    """Everyone who ever sponsored in public, the first one first."""
    people, after = {}, None
    for _ in range(100):
        call = ["gh", "api", "graphql", "-f", "query=" + QUERY, "-f", "owner=" + owner] + (["-f", "after=" + after] if after else [])
        answer = json.loads(subprocess.run(call, check=True, capture_output=True, encoding="utf-8", timeout=60).stdout)
        page = answer["data"]["user"]["sponsorshipsAsMaintainer"]
        for node in page["nodes"]:
            who = node and node["sponsorEntity"]
            if who and who.get("login"):
                people.setdefault(who["login"], who.get("name"))
        if not page["pageInfo"]["hasNextPage"]:
            return people
        after = page["pageInfo"]["endCursor"]
    sys.exit("GitHub does not stop sending pages.")


def plain(text):
    """A name as plain text: nothing in it can become a link, a picture, a tag or a mark of the README."""
    text = unicodedata.normalize("NFC", str(text))
    text = "".join(c if c.isprintable() else " " if c.isspace() else "" for c in text)
    text = re.sub(r"[\u115f\u1160\u2800\u3164\uffa0]", " ", text)                     # they count as letters and show nothing
    text = re.sub(r"([\u0300-\u036f\u0483-\u0489\u1ab0-\u1aff\u1dc0-\u1dff\u20d0-\u20ff\ufe20-\ufe2f]{2})[\u0300-\u036f\u0483-\u0489\u1ab0-\u1aff\u1dc0-\u1dff\u20d0-\u20ff\ufe20-\ufe2f]+", r"\1", text)
    text = " ".join(text.split())[:60].strip().replace("@", "\uff20")                 # a mail address would become a link
    return "".join(f"&#{ord(c)};" if c.isascii() and not c.isalnum() and c != " " else c for c in text)


def web(link):
    """The link if it is an ordinary web address that hides nothing, or nothing."""
    if not isinstance(link, str) or len(link) > 300 or not link.isascii() or re.search(r"[\s\\<>\"'`\x00-\x1f\x7f]", link):
        return ""
    try:
        parts = urlsplit(link)
        good = parts.scheme in ("http", "https") and "@" not in parts.netloc and re.fullmatch(r"([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z][a-z0-9-]*[a-z0-9]", parts.hostname or "") and (parts.port or 443) > 0
    except ValueError:
        return ""
    return link if good else ""


def lines(people, wishes):
    wishes = {login.lower(): wish for login, wish in wishes.items()}
    rows = []
    for login, name in people.items():
        wish = wishes.get(login.lower(), {})
        if wish.get("hide") or not re.fullmatch(r"[A-Za-z0-9_-]+", login):
            continue
        link = web(wish.get("link")) or f"https://github.com/{login}"
        shown = plain(wish.get("name") or name or "") or plain(login)
        rows.append((not wish.get("first"), f'- <a href="{html.escape(link)}"><img src="https://github.com/{login}.png?size=40" width="20" alt=""> {shown}</a>'))
    rows = [row for _, row in sorted(rows, key=lambda r: r[0])]
    return rows[:MOST] + ([f"- and {len(rows) - MOST} more. Thank you all!"] if len(rows) > MOST else [])


def write(people, wishes, readme=README):
    with open(readme, encoding="utf-8", newline="") as f:
        text = f.read()
    if text.count(START) != 1 or text.count(END) != 1 or text.index(START) > text.index(END):
        sys.exit("The two sponsors marks are not in the README once each.")
    new = "\r\n" if "\r\n" in text else "\n"
    before, rest = text.split(START)
    after = rest.split(END)[1]
    fresh = before + START + new + new.join(lines(people, wishes) or [NOBODY]) + new + END + after
    if fresh != text:
        with open(readme, "w", encoding="utf-8", newline="") as f:
            f.write(fresh)
    return fresh != text


if __name__ == "__main__":
    wishes = {}
    if os.path.exists(WISHES):
        with open(WISHES, encoding="utf-8") as f:
            wishes = json.load(f)
        if not isinstance(wishes, dict) or not all(isinstance(wish, dict) for wish in wishes.values()):
            sys.exit(WISHES + ' must look like {"octocat": {"name": "Mona"}}')
    found = ask(OWNER)
    print(len(found), "public sponsors;", "the list has changed" if write(found, wishes) else "nothing new")
