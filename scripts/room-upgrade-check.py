#!/usr/bin/env python3
"""Proves a Room migration on real SQLite files, on the host, without a device.

usage: room-upgrade-check.py <generated *_Impl.java> <source file with the Migration> <from> <to>

Builds a database of version <from> with rows in every table, runs the SQL of
Migration(<from>, <to>), then checks that (1) the schema equals the one Room
generated for <to>, object by object, and (2) every row of every table is
unchanged. The <from> schema is the <to> schema without the objects the
migration creates, so this covers migrations that only add tables or indexes;
it stops with an error for anything else. It uses the host's SQLite: it does
not run Room's own validation code or an encrypted database.
"""
import re, sqlite3, sys, tempfile, os

STR = r'execSQL\(\s*"((?:[^"\\]|\\.)*)"\s*\)'

def unescape(s):
    return s.replace('\\"', '"').replace("\\'", "'").replace("\\\\", "\\")

def name_of(sql):
    m = re.match(r"CREATE\s+(?:UNIQUE\s+)?(?:VIRTUAL\s+)?(TABLE|INDEX)\s+(?:IF NOT EXISTS\s+)?[`\"]?(\w+)", sql, re.I)
    return (m.group(1).upper(), m.group(2)) if m else None

def schema(db):
    rows = db.execute("SELECT type, name, tbl_name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'").fetchall()
    norm = lambda s: re.sub(r"\s+", " ", (s or "").replace("IF NOT EXISTS ", "")).strip()
    return {(t, n): (tbl, norm(s)) for t, n, tbl, s in rows}

def dump(db):
    out = {}
    for (t, n) in schema(db):
        if t == "table":
            out[n] = db.execute(f"SELECT * FROM `{n}` ORDER BY rowid").fetchall()
    return out

def fill(db, rows_per_table=3):
    for (t, n) in sorted(schema(db)):
        if t != "table" or n == "room_master_table":
            continue
        cols = db.execute(f"PRAGMA table_info(`{n}`)").fetchall()
        for r in range(1, rows_per_table + 1):
            vals = []
            for _, cname, ctype, _, _, _ in cols:
                ctype = (ctype or "").upper()
                if "INT" in ctype: vals.append(r * 1000 + len(vals))
                elif "REAL" in ctype or "FLOA" in ctype or "DOUB" in ctype: vals.append(r + 0.25)
                elif "BLOB" in ctype: vals.append(bytes([r, 0, 255, 7]))
                else: vals.append(f"{n}.{cname} row {r} \u0645\u0631\u062d\u0628\u0627 '\"")
            db.execute(f"INSERT INTO `{n}` VALUES ({','.join('?' * len(vals))})", vals)
    db.commit()

def main():
    impl, src, old, new = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
    java = open(impl, encoding="utf-8").read()
    m = re.search(r"RoomOpenHelper\.(?:Delegate|Callback)\((\d+)\)", java)
    if not m or int(m.group(1)) != new:
        sys.exit(f"FAIL: generated code is for version {m.group(1) if m else '?'}, not {new}")
    body = java[java.index("createAllTables"):java.index("dropAllTables")]
    create = [unescape(s) for s in re.findall(STR, body)]
    create = [s for s in create if name_of(s)]
    text = open(src, encoding="utf-8").read()
    m = re.search(r"Migration\(\s*%d\s*,\s*%d\s*\)" % (old, new), text)
    if not m:
        sys.exit(f"FAIL: no Migration({old}, {new}) in {src}")
    end = re.search(r"\n\s*(private\s+)?val\s+MIGRATION_|\n\s*/\*\*", text[m.end():])
    block = text[m.end(): m.end() + (end.start() if end else len(text))]
    steps = [unescape(s) for s in re.findall(STR, block)]
    if not steps or any(not name_of(s) for s in steps):
        sys.exit("FAIL: this check only covers migrations that create tables or indexes")
    added = {name_of(s) for s in steps}
    tmp = tempfile.mkdtemp(prefix="room-upgrade-")
    fresh = sqlite3.connect(os.path.join(tmp, "fresh.db"))
    for s in create: fresh.execute(s)
    path = os.path.join(tmp, "upgrade.db")
    db = sqlite3.connect(path)
    for s in create:
        if name_of(s) not in added: db.execute(s)
    db.execute(f"PRAGMA user_version = {old}")
    fill(db)
    before = dump(db)
    db.close()
    db = sqlite3.connect(path)   # reopen the file, as the app would
    for s in steps: db.execute(s)
    db.execute(f"PRAGMA user_version = {new}")
    db.commit()
    after, want, got = dump(db), schema(fresh), schema(db)
    ok = True
    for k in sorted(set(want) | set(got)):
        if want.get(k) != got.get(k):
            ok = False; print("SCHEMA DIFFERS:", k)
    for t in sorted(before):
        if before[t] != after.get(t):
            ok = False; print("ROWS DIFFER:", t)
    if db.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
        ok = False; print("INTEGRITY CHECK FAILED")
    tables = [t for t in before if t != "room_master_table"]
    print(f"tables={len(tables)} rows={sum(len(before[t]) for t in tables)} "
          f"objects={len(got)} added={sorted(n for _, n in added)}")
    print("PASS" if ok else "FAIL")
    sys.exit(0 if ok else 1)

main()
