"""Convert one explicitly selected, closed OurWorld creative database copy to a Write book.

No phone access, automatic discovery, directory scan, network, or changes to the source.
Python 3.10+. Give this script only your own trusted, consistent SQLite snapshot.
"""
import argparse
from contextlib import closing
import hashlib
from pathlib import Path
import sqlite3
import struct
import sys


def open_snapshot(source):
    path = Path(source).resolve(strict=True)
    if not path.is_file() or path.stat().st_size > 1024**3:
        raise ValueError("需要一个不超过 1 GiB 的独立数据库文件。")
    for suffix in ("-wal", "-journal"):
        extra = Path(str(path) + suffix)
        if extra.exists() and extra.stat().st_size:
            raise ValueError("检测到未合并的日志，请改用已正常关闭并完整备份的数据库。")
    with path.open("rb") as file:
        if file.read(16) != b"SQLite format 3\0":
            raise ValueError("不是可读的 SQLite 数据库。")
    db = sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)
    try:
        db.execute("PRAGMA query_only=ON")
        db.execute("PRAGMA trusted_schema=OFF")
        if hasattr(db, "setlimit"):
            db.setlimit(sqlite3.SQLITE_LIMIT_LENGTH, 32 * 1024 * 1024)
        if db.execute("PRAGMA user_version").fetchone()[0] != 15:
            raise ValueError("只支持 OurWorld 创作数据库 v15。")
        tables = {row[0] for row in db.execute(
            "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('copies','threads','messages')"
        )}
        if tables != {"copies", "threads", "messages"}:
            raise ValueError("缺少预期的创作表。")
        return db
    except Exception:
        db.close()
        raise


def copy_list(db):
    return db.execute("SELECT id,name FROM copies ORDER BY rowid")


def units(text):
    return len(text.encode("utf-16-le")) // 2


def split_body(text):
    start = 0
    used = 0
    for i, c in enumerate(text):
        cost = 2 if ord(c) > 0xFFFF else 1
        if used + cost > 250_000:
            yield text[start:i]
            start, used = i, 0
        used += cost
    yield text[start:]


def make_archive(db, number):
    chosen = next((row for i, row in enumerate(copy_list(db), 1) if i == number), None)
    if chosen is None:
        raise ValueError("请输入 --list 中显示的副本序号。")
    copy_id, name = chosen
    out = bytearray(b"WRTBOOK\n")
    remaining = 8_000_000

    def integer(n):
        out.extend(struct.pack(">I", n))

    def field(text, limit=256):
        nonlocal remaining
        if not isinstance(text, str) or "\x00" in text or units(text) > limit:
            raise ValueError("字段类型不符或文本过长，请检查书名或章名。")
        remaining -= units(text)
        if remaining < 0:
            raise ValueError("超过单书 800 万字符上限，请改用分册文本。")
        raw = text.encode("utf-8")
        integer(len(raw))
        out.extend(raw)

    integer(1)
    field(name.strip() or "旧创作")
    field("")  # Author
    field("")  # Description: no system prompt or character information.
    integer(1)
    field("原作正文")
    offset = len(out)
    integer(0)
    chapters, messages = 0, 0
    for thread, title in db.execute(
        "SELECT id,title FROM threads WHERE copy_id=? ORDER BY story_order,updated,id", (copy_id,)
    ):
        paragraphs = []
        length = 0
        for (paragraph,) in db.execute(
            "SELECT body FROM messages WHERE thread_id=? AND role='assistant' AND complete=1 ORDER BY id",
            (thread,),
        ):
            if not paragraph.strip():
                continue
            length += units(paragraph) + (2 if paragraphs else 0)
            if length > remaining:
                raise ValueError("超过单书 800 万字符上限，请改用分册文本。")
            paragraphs.append(paragraph)
            messages += 1
        if not paragraphs:
            continue
        for part, body in enumerate(split_body("\n\n".join(paragraphs)), 1):
            chapters += 1
            if chapters > 10_000:
                raise ValueError("超过单书 1 万章上限，请改用分册文本。")
            label = title.strip() or f"第{chapters}章"
            field(label if part == 1 else f"{label}（续 {part}）")
            field(body, 250_000)
            field("")  # No outline
            out.append(0)  # Not marked finished
            integer(0)  # No pending AI drafts
    if not messages:
        raise ValueError("该副本没有已完成的助手正文，未创建文件。")
    struct.pack_into(">I", out, offset, chapters)
    out.extend(hashlib.sha256(out).digest())
    return out, chapters, messages


def convert(source, number, destination):
    path = Path(destination)
    if path.suffix.lower() != ".wbook":
        raise ValueError("目标文件必须以 .wbook 结尾。")
    with closing(open_snapshot(source)) as db:
        data, chapters, messages = make_archive(db, number)
    with path.open("xb") as file:  # Never replace an existing document.
        file.write(data)
    return chapters, messages


def main():
    parser = argparse.ArgumentParser(description="将自有的 OurWorld 创作 v15 数据库副本转换为单本作品。")
    parser.add_argument("snapshot", type=Path, help="已持有的完整 ai-creative.db 文件副本")
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument("--list", action="store_true", help="仅列出副本序号和名称")
    action.add_argument("--copy", type=int, help="要导出正文的副本序号，从 1 开始")
    parser.add_argument("--out", type=Path, help="新建 .wbook 文件，不覆盖已有文件")
    args = parser.parse_args()
    if args.list:
        with closing(open_snapshot(args.snapshot)) as db:
            for i, (_, name) in enumerate(copy_list(db), 1):
                print(i, "".join(c if c.isprintable() else " " for c in name.strip())[:256], sep="\t")
    else:
        if args.out is None:
            parser.error("--copy 需要 --out")
        chapters, messages = convert(args.snapshot, args.copy, args.out)
        print(f"已导出 {messages} 段已完成的助手正文，共 {chapters} 章。未导出用户输入、角色或状态。")


if __name__ == "__main__":
    try:
        main()
    except FileExistsError:
        sys.exit("目标已存在，请选择新的文件名。")
    except (ValueError, OSError, sqlite3.Error, TypeError, AttributeError) as exc:
        sys.exit(f"未能完成转换，请勿使用未完成的文件：{exc}")
