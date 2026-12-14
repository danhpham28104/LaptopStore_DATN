#!/usr/bin/env python3
"""[DEMO-5A hardening] Công cụ DUY NHẤT được hỗ trợ để chạy script ghi trong database/migrations/mysql.

    python scripts/db_migrate.py check    --db TEN_DB
    python scripts/db_migrate.py apply    V5A_1 --db TEN_DB --confirm-db TEN_DB --backup-dir D:\\Backups
    python scripts/db_migrate.py rollback U5A   --db TEN_DB --confirm-db TEN_DB --backup-dir D:\\Backups \\
                                                --accept-data-loss "XOA DU LIEU U5A TRONG TEN_DB"

Bốn bước tách rời, bước sau chỉ chạy khi bước trước đạt:
  1. XÁC MINH đích (tên DB, đúng là LaptopStore, không còn kết nối khác, script đúng mã băm trong MANIFEST.sha256).
  2. SAO LƯU bằng mysqldump rồi KHÔI PHỤC THẬT vào một database tạm và so từng bảng (cấu trúc, số dòng, CHECKSUM).
  3. PHÊ DUYỆT: ghi một dòng dùng-một-lần vào ls_migration_guard.approval (script SQL tự kiểm tra dòng này).
  4. THỰC THI bằng mysql batch, kiểm tra mã thoát, trạng thái script trả về, cấu trúc sau khi chạy và dữ liệu cũ.

Mã thoát: 0 = xong và đã xác minh · 2 = TỪ CHỐI, database đích KHÔNG đổi · 3 = lỗi giữa chừng, database CÓ THỂ đã đổi
(dùng bản sao lưu được in ra). --dry-run dừng sau bước 1.

Kết nối: --defaults-file my.cnf, hoặc --host/--port/--user (hay --socket) + biến môi trường MYSQL_PWD. Công cụ không nhận
mật khẩu qua tham số và không in mật khẩu. Chỉ dùng thư viện chuẩn Python 3.9+.
"""
import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
import uuid
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SQL_DIR = ROOT / "database" / "migrations" / "mysql"
GUARD = "ls_migration_guard"
SYSTEM_DBS = {"mysql", "sys", "information_schema", "performance_schema", GUARD}
PRODUCTION_DB = "laptopstore_db"
PRODUCTION_PHRASE = "DA DUOC DUYET NANG CAP laptopstore_db"

_COL = ("(SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
        "AND TABLE_NAME='{0}' AND COLUMN_NAME IN ({1}))")
_TAB = "(SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN ({0}))"
_UQ = ("(SELECT COUNT(*) FROM (SELECT INDEX_NAME, GROUP_CONCAT(COLUMN_NAME ORDER BY COLUMN_NAME) c FROM "
       "information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='{0}' AND NON_UNIQUE=0 "
       "GROUP BY INDEX_NAME) x WHERE x.c='{1}')")
_PROMO_TABLES = "'promotion_campaign','promotion_target','promotion_usage'"
_PROMO_COLS = "'list_unit_price','regular_unit_price','promotion_id'"
# [V5AE_2] (bảng, cột, các COLUMN_TYPE chấp nhận). Hậu kiểm: ĐỦ sáu cột, ĐÚNG kiểu, cho phép NULL, không phải cột sinh.
# 'bigint(20)' là cách MySQL < 8.0.19 hiển thị BIGINT. Phải khớp CHỐT 4 trong V5AE_2__schema_readiness_legacy_columns.sql.
V5AE_2_COLUMNS = (
    ("orders", "inventory_reserved", ("tinyint(1)",)),
    ("orders", "voucher_refunded", ("tinyint(1)",)),
    ("otp_verification", "order_id", ("bigint", "bigint(20)")),
    ("payment", "received_amount", ("decimal(19,2)",)),
    ("payment", "reconciliation_note", ("varchar(500)",)),
    ("payment", "simulated_demo", ("tinyint(1)",)),
)
_V5AE_2_OK = ("(SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND IS_NULLABLE='YES' "
              "AND EXTRA NOT LIKE '%VIRTUAL GENERATED%' AND EXTRA NOT LIKE '%STORED GENERATED%' AND ("
              + " OR ".join(f"(TABLE_NAME='{t}' AND COLUMN_NAME='{c}' AND COLUMN_TYPE IN ({','.join(repr(x) for x in ty)}))"
                            for t, c, ty in V5AE_2_COLUMNS)
              + f"))={len(V5AE_2_COLUMNS)}")

# tên -> (file, điều kiện SQL phải đúng sau khi chạy, bảng được phép đổi nội dung/cấu trúc)
SCRIPTS = {
    "V4E_1": ("V4E_1__orderitem_unit_cost.sql", _COL.format("orderitem", "'unit_cost'") + "=1", {"orderitem"}),
    "V4E_2": ("V4E_2__orders_order_code_unique.sql", _UQ.format("orders", "order_code") + ">=1", {"orders"}),
    "V4F_1": ("V4F_1__checkout_idempotency.sql", _UQ.format("checkout_idempotency", "idem_key,user_id") + ">=1",
              {"checkout_idempotency"}),
    "V5A_1": ("V5A_1__promotion_tables.sql", _TAB.format(_PROMO_TABLES) + "=3 AND "
              + _UQ.format("promotion_usage", "campaign_id,order_id") + ">=1",
              {"promotion_campaign", "promotion_target", "promotion_usage"}),
    "V5A_2": ("V5A_2__orderitem_price_basis.sql", _COL.format("orderitem", _PROMO_COLS) + "=3", {"orderitem"}),
    "V5AE_1": ("V5AE_1__payment_transaction.sql", _UQ.format("payment_transaction", "transaction_id") + ">=1", {"payment_transaction"}),
    # Không có U5AE_2: bỏ sáu cột này làm ứng dụng không khởi động – cần quay lại thì khôi phục bản sao lưu.
    "V5AE_2": ("V5AE_2__schema_readiness_legacy_columns.sql", _V5AE_2_OK, {"orders", "otp_verification", "payment"}),
    "V5C1A_1": ("V5C1A_1__voucher_visibility_and_user_voucher.sql",
                _COL.format("voucher", "'visibility'") + "=1 AND " + _UQ.format("user_voucher", "user_id,voucher_id") + ">=1",
                {"voucher", "user_voucher"}),
    "U4E": ("U4E__rollback_4e.sql", _COL.format("orderitem", "'unit_cost'") + "=0", {"orderitem", "orders"}),
    "U4F": ("U4F__rollback_4f.sql", _TAB.format("'checkout_idempotency'") + "=0", {"checkout_idempotency"}),
    "U5A": ("U5A__rollback_5a.sql", _TAB.format(_PROMO_TABLES) + "=0 AND " + _COL.format("orderitem", _PROMO_COLS) + "=0",
            {"promotion_campaign", "promotion_target", "promotion_usage", "orderitem"}),
    "U5AE": ("U5AE__rollback_5ae.sql", _TAB.format("'payment_transaction'") + "=0", {"payment_transaction"}),
    "U5C1A": ("U5C1A__rollback_5c1a.sql",
              _TAB.format("'user_voucher'") + "=0 AND " + _COL.format("voucher", "'visibility'") + "=0",
              {"voucher", "user_voucher"}),
}


class Refused(Exception):
    """Từ chối: chưa có thay đổi nào ở database đích."""


class Failed(Exception):
    """Lỗi sau khi đã bắt đầu thực thi."""


def say(msg):
    print(msg, flush=True)


class Client:
    def __init__(self, a):
        self.mysql = self._tool(a.mysql_bin, "mysql")
        self.mysqldump = self._tool(a.mysql_bin, "mysqldump")
        self.conn = []
        if a.defaults_file:
            # phải là tham số đầu tiên; --defaults-file khiến client không đọc file cấu hình nào khác
            self.conn.append("--defaults-file=" + str(Path(a.defaults_file).resolve()))
        else:
            self.conn.append("--no-defaults")
        if a.socket:
            self.conn += ["--protocol=SOCKET", "--socket=" + a.socket]
        else:
            if a.host:
                self.conn += ["--protocol=TCP", "--host=" + a.host]
            if a.port:
                self.conn.append("--port=" + str(a.port))
        if a.user:
            self.conn.append("--user=" + a.user)

    @staticmethod
    def _tool(folder, name):
        path = shutil.which(name, path=folder) if folder else shutil.which(name)
        if not path:
            raise Refused(f"Không tìm thấy '{name}'. Thêm thư mục bin của MySQL vào PATH hoặc dùng --mysql-bin.")
        return path

    def run(self, sql, db=None):
        """Trả về (mã thoát, stdout, stderr). mysql batch dừng ở lỗi đầu tiên; KHÔNG dùng --force."""
        cmd = [self.mysql, *self.conn, "--batch", "--skip-column-names", "--raw", "--connect-timeout=10",
               "--default-character-set=utf8mb4"] + ([db] if db else [])
        p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        return p.returncode, p.stdout.decode("utf-8", "replace"), p.stderr.decode("utf-8", "replace").strip()

    def query(self, sql, db=None):
        code, out, err = self.run(sql, db)
        if code != 0:
            raise Refused(f"Truy vấn kiểm tra thất bại (mã {code}): {err}")
        return [line.split("\t") for line in out.splitlines()]

    def scalar(self, sql, db=None):
        rows = self.query(sql, db)
        if len(rows) != 1 or len(rows[0]) != 1:
            raise Refused("Truy vấn kiểm tra trả về kết quả không mong đợi.")
        return rows[0][0]


def script_text(name):
    """Nội dung script (chuẩn hóa LF) sau khi đối chiếu mã băm đã commit."""
    file = SQL_DIR / SCRIPTS[name][0]
    text = file.read_bytes().replace(b"\r\n", b"\n")
    digest = hashlib.sha256(text).hexdigest()
    manifest = dict(reversed(line.split()) for line in (SQL_DIR / "MANIFEST.sha256").read_text("utf-8").splitlines() if line.strip())
    if manifest.get(file.name) != digest:
        raise Refused(f"{file.name} khác mã băm trong MANIFEST.sha256 – script đã bị sửa. Không chạy.")
    return text.decode("utf-8")


def fingerprint(c, db):
    """{bảng: (dấu vân tay cấu trúc, số dòng, CHECKSUM)} của mọi bảng – dùng cho cả so khôi phục lẫn chứng minh "không đổi"."""
    tables = [r[0] for r in c.query(f"SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='{db}' "
                                    "AND TABLE_TYPE='BASE TABLE' ORDER BY TABLE_NAME;")]
    if not tables:
        return {}
    for t in tables:
        if not re.fullmatch(r"[A-Za-z0-9_$]+", t):
            raise Refused(f"Tên bảng lạ: {t!r}")
    shape = {t: [] for t in tables}
    for q in ("SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, IFNULL(COLUMN_DEFAULT,'~'), EXTRA FROM "
              f"information_schema.COLUMNS WHERE TABLE_SCHEMA='{db}' ORDER BY TABLE_NAME, ORDINAL_POSITION;",
              "SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME FROM information_schema.STATISTICS "
              f"WHERE TABLE_SCHEMA='{db}' ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX;",
              "SELECT TABLE_NAME, CONSTRAINT_NAME, COLUMN_NAME, REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME FROM "
              f"information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA='{db}' AND REFERENCED_TABLE_NAME IS NOT NULL ORDER BY 1,2,3;"):
        for row in c.query(q):
            if row[0] in shape:
                shape[row[0]].append(tuple(row[1:]))
    rows = dict(c.query(" UNION ALL ".join(f"SELECT '{t}', COUNT(*) FROM `{t}`" for t in tables) + ";", db))
    sums = {r[0].split(".", 1)[1]: r[1] for r in c.query("CHECKSUM TABLE " + ", ".join(f"`{t}`" for t in tables) + ";", db)}
    if any(sums.get(t, "NULL") == "NULL" for t in tables):
        raise Refused("Không đọc được CHECKSUM của mọi bảng.")
    return {t: (hashlib.sha256(repr(shape[t]).encode()).hexdigest()[:16], rows[t], sums[t]) for t in tables}


def verify_target(c, a):
    say(f"[1/4] Xác minh đích: {a.db}")
    server = c.query("SELECT @@server_uuid, VERSION(), @@hostname, @@port;")[0]
    if c.scalar(f"SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE BINARY SCHEMA_NAME='{a.db}';") != "1":
        raise Refused(f"Không có database tên chính xác '{a.db}' trên máy chủ {server[2]}:{server[3]}.")
    present = c.scalar(f"SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='{a.db}' "
                       "AND TABLE_NAME IN ('orders','orderitem','payment','product');")
    if present != "4":
        raise Refused(f"'{a.db}' không giống database LaptopStore (thiếu orders/orderitem/payment/product).")
    say(f"      máy chủ {server[2]}:{server[3]} · MySQL {server[1]} · uuid {server[0]}")
    return server[0]


def refuse_if_in_use(c, db):
    others = c.query(f"SELECT ID, USER, IFNULL(HOST,'') FROM information_schema.PROCESSLIST WHERE DB='{db}' AND ID<>CONNECTION_ID();")
    if others:
        raise Refused(f"Còn {len(others)} kết nối khác tới '{db}' (ứng dụng/công cụ đang mở). Tắt hết rồi chạy lại.")


def backup_and_prove_restore(c, db, folder, run_id):
    say("[2/4] Sao lưu và THỬ KHÔI PHỤC bản sao lưu")
    before = fingerprint(c, db)
    out = folder / f"{db}_{datetime.now():%Y%m%d_%H%M%S}_{run_id[:8]}.sql"
    cmd = [c.mysqldump, *c.conn, "--single-transaction", "--routines", "--triggers", "--hex-blob", "--no-tablespaces",
           "--set-gtid-purged=OFF", "--default-character-set=utf8mb4", f"--result-file={out}", db]
    p = subprocess.run(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise Refused(f"mysqldump lỗi (mã {p.returncode}): {p.stderr.decode('utf-8', 'replace').strip()}")
    if not out.is_file() or out.stat().st_size == 0:
        raise Refused("mysqldump không tạo ra file sao lưu.")
    data = out.read_bytes()
    if b"-- Dump completed" not in data[-200:]:
        raise Refused("File sao lưu không có dấu kết thúc 'Dump completed' – bản sao lưu bị cắt cụt.")
    digest = hashlib.sha256(data).hexdigest()

    scratch = f"ls_restore_check_{run_id[:12]}"
    if c.scalar(f"SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{scratch}';") != "0":
        raise Refused(f"Database tạm {scratch} đã tồn tại.")
    c.query(f"CREATE DATABASE `{scratch}` CHARACTER SET utf8mb4;")
    try:
        with out.open("rb") as f:
            r = subprocess.run([c.mysql, *c.conn, "--batch", "--default-character-set=utf8mb4", scratch], stdin=f,
                               stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        if r.returncode != 0:
            raise Refused(f"KHÔNG khôi phục được bản sao lưu (mã {r.returncode}): {r.stderr.decode('utf-8', 'replace').strip()}")
        restored = fingerprint(c, scratch)
    finally:
        c.query(f"DROP DATABASE `{scratch}`;")
    after = fingerprint(c, db)
    if before != after:
        raise Refused("Dữ liệu nguồn thay đổi trong lúc sao lưu – còn ứng dụng đang ghi. Tắt ứng dụng rồi chạy lại.")
    if restored != before:
        diff = sorted(t for t in set(before) | set(restored) if before.get(t) != restored.get(t))
        raise Refused(f"Bản khôi phục KHÁC bản gốc ở bảng: {', '.join(diff)}. Không dùng bản sao lưu này.")
    say(f"      {out}  ({out.stat().st_size:,} byte, sha256 {digest[:16]}…) – khôi phục khớp {len(before)} bảng")
    return out, digest, before


def grant_approval(c, a, run_id, server_uuid, backup, digest, rollback):
    say("[3/4] Ghi phê duyệt dùng một lần (hết hạn sau 10 phút)")
    name = backup.name.replace("'", "")
    c.query(f"""CREATE DATABASE IF NOT EXISTS {GUARD} CHARACTER SET utf8mb4;
CREATE TABLE IF NOT EXISTS {GUARD}.approval (
  run_id CHAR(32) CHARACTER SET ascii NOT NULL PRIMARY KEY, script VARCHAR(20) NOT NULL, target_db VARCHAR(64) NOT NULL,
  server_uuid CHAR(36) NOT NULL, backup_file VARCHAR(255) NOT NULL, backup_sha256 CHAR(64) NOT NULL,
  restore_verified_at DATETIME(6) NOT NULL, accept_data_loss TINYINT NOT NULL, created_by VARCHAR(288) NOT NULL,
  created_at DATETIME(6) NOT NULL, expires_at DATETIME(6) NOT NULL, used_at DATETIME(6) NULL) ENGINE=InnoDB;
INSERT INTO {GUARD}.approval VALUES ('{run_id}', '{a.script}', '{a.db}', '{server_uuid}', '{name}', '{digest}', NOW(6),
  {1 if rollback else 0}, CURRENT_USER(), NOW(6), NOW(6) + INTERVAL 10 MINUTE, NULL);""")


def execute(c, a, text, run_id, before):
    """Từ đây trở đi, "không đổi gì" chỉ được kết luận khi đã ĐỌC LẠI database và thấy giống hệt trước khi chạy."""
    say(f"[4/4] Chạy {SCRIPTS[a.script][0]}")
    code, out, err = c.run(f"SET @target_db='{a.db}', @ls_run_id='{run_id}';\n{text}", a.db)
    lines = [x for x in out.splitlines() if x.strip()]
    status = lines[-1] if lines else "(không có trạng thái)"
    say(f"      mysql thoát mã {code} · trạng thái: {status}")
    try:
        after = fingerprint(c, a.db)
        post_ok = c.scalar(f"SELECT {SCRIPTS[a.script][1]};", a.db) == "1"
    except Exception as e:
        raise Failed(f"Không đọc lại được database sau khi chạy: {e}") from e
    if code != 0 or not re.match(re.escape(a.script) + r" (APPLIED|ALREADY_PRESENT|DONE)\b", status):
        if after == before:
            raise Refused(f"Script dừng và KHÔNG đổi gì: {status} {err}")
        raise Failed(f"Script lỗi giữa chừng (mã {code}): {status} {err}")
    if not post_ok:
        raise Failed("Script báo thành công nhưng cấu trúc sau khi chạy không đúng mong đợi.")
    touched = sorted(t for t in set(before) | set(after) if before.get(t) != after.get(t))
    if any(t not in SCRIPTS[a.script][2] for t in touched):
        raise Failed(f"Có bảng ngoài phạm vi bị đổi: {', '.join(touched)}")
    for t in touched:
        if t in before and t in after and before[t][1] != after[t][1]:
            raise Failed(f"Số dòng của bảng {t} thay đổi: {before[t][1]} → {after[t][1]}")
    say(f"XONG. Đã xác minh cấu trúc; bảng thay đổi: {', '.join(touched) or 'không có'}; mọi bảng khác giữ nguyên CHECKSUM.")


def build_parser():
    p = argparse.ArgumentParser(description="Migration MySQL LaptopStore (fail-closed)", allow_abbrev=False)
    sub = p.add_subparsers(dest="cmd", required=True)
    common = argparse.ArgumentParser(add_help=False, allow_abbrev=False)
    common.add_argument("--db", required=True)
    for opt in ("--defaults-file", "--host", "--port", "--user", "--socket", "--mysql-bin"):
        common.add_argument(opt)
    sub.add_parser("check", parents=[common], help="Chỉ đọc: kiểm tra schema", allow_abbrev=False)
    for cmd, prefix in (("apply", "V"), ("rollback", "U")):
        s = sub.add_parser(cmd, parents=[common], allow_abbrev=False)
        s.add_argument("script", choices=[k for k in SCRIPTS if k.startswith(prefix)])
        s.add_argument("--confirm-db", required=True, help="Gõ lại đúng tên database")
        s.add_argument("--backup-dir", required=True, help="Thư mục sao lưu, ngoài mọi git repository")
        s.add_argument("--production-approval", default="", help=f"Bắt buộc với {PRODUCTION_DB}")
        s.add_argument("--dry-run", action="store_true")
        if cmd == "rollback":
            s.add_argument("--accept-data-loss", default="")
    return p


def run(a):
    if not re.fullmatch(r"[A-Za-z0-9_]{1,64}", a.db):
        raise Refused("Tên database chỉ được gồm chữ, số và dấu gạch dưới.")
    if a.db.lower() in SYSTEM_DBS or a.db.lower().startswith("ls_restore_check_"):
        raise Refused(f"'{a.db}' là database hệ thống/tạm.")
    if a.cmd == "check":
        c = Client(a)
        verify_target(c, a)
        for name, (file, cond, _) in SCRIPTS.items():
            if name.startswith("V"):
                say(f"  {'OK   ' if c.scalar(f'SELECT {cond};', a.db) == '1' else 'THIEU'} {name}  ({file})")
        return
    # Mọi kiểm tra không cần kết nối đứng trước kết nối đầu tiên
    if a.confirm_db != a.db:
        raise Refused(f"--confirm-db '{a.confirm_db}' khác --db '{a.db}'.")
    if a.db.lower() == PRODUCTION_DB and a.production_approval != PRODUCTION_PHRASE:
        raise Refused(f"'{a.db}' là database gốc: cần được duyệt và --production-approval \"{PRODUCTION_PHRASE}\".")
    rollback = a.cmd == "rollback"
    if rollback and a.accept_data_loss != f"XOA DU LIEU {a.script} TRONG {a.db}":
        raise Refused(f"Hoàn tác XÓA DỮ LIỆU: cần --accept-data-loss \"XOA DU LIEU {a.script} TRONG {a.db}\".")
    text = script_text(a.script)
    folder = Path(a.backup_dir).resolve()
    if not folder.is_dir():
        raise Refused(f"Thư mục sao lưu không tồn tại: {folder}")
    if any((d / ".git").exists() for d in (folder, *folder.parents)):
        raise Refused("Thư mục sao lưu nằm trong một git repository – chọn nơi khác để không commit nhầm dữ liệu.")
    c = Client(a)
    server_uuid = verify_target(c, a)
    refuse_if_in_use(c, a.db)
    if a.dry_run:
        say("DRY-RUN: đích hợp lệ. Chưa sao lưu, chưa chạy gì.")
        return
    run_id = uuid.uuid4().hex
    backup, digest, before = backup_and_prove_restore(c, a.db, folder, run_id)
    refuse_if_in_use(c, a.db)
    grant_approval(c, a, run_id, server_uuid, backup, digest, rollback)
    try:
        execute(c, a, text, run_id, before)
    except Failed as e:
        raise Failed(f"{e}\n  Bản sao lưu đã kiểm chứng: {backup}") from e
    finally:
        c.run(f"UPDATE {GUARD}.approval SET expires_at = NOW(6) WHERE run_id='{run_id}' AND expires_at > NOW(6);")


def main(argv=None):
    for s in (sys.stdout, sys.stderr):
        if hasattr(s, "reconfigure"):
            s.reconfigure(encoding="utf-8", errors="replace")
    try:
        a = build_parser().parse_args(argv)
        run(a)
        return 0
    except Refused as e:
        say(f"TỪ CHỐI – database đích không đổi: {e}")
        return 2
    except Failed as e:
        say(f"THẤT BẠI – database đích CÓ THỂ đã đổi: {e}")
        return 3
    except Exception as e:  # noqa: BLE001 - lỗi lạ không bao giờ được trông như "không đổi gì"
        say(f"THẤT BẠI – lỗi ngoài dự kiến, kiểm tra bằng lệnh 'check': {type(e).__name__}: {e}")
        return 3
    except KeyboardInterrupt:
        say("THẤT BẠI – bị ngắt; kiểm tra bằng lệnh 'check' trước khi chạy lại.")
        return 3


if __name__ == "__main__":
    sys.exit(main())
