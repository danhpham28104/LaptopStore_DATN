#!/usr/bin/env python3
"""Kiểm thử fail-closed của migration MySQL bằng CLIENT MYSQL THẬT (tương tác qua pty, batch, --force) và db_migrate.py.

CHỈ chạy trên máy chủ MySQL vứt đi được: cần LS_SANDBOX_SOCKET (socket) và user root không mật khẩu; TỪ CHỐI nếu máy chủ
nghe cổng 3306 hoặc có database laptopstore_db. Mọi database test có tiền tố ls_t_ và bị xóa khi xong.

    LS_SANDBOX_SOCKET=/tmp/mysqltest/run/mysqld.sock python3 -m unittest -v scripts/test_db_migrate.py
    LS_SQL_DIR=/duong/dan/script/cu ...   # chạy nhóm Direct với bộ script khác (để chứng minh test bắt được lỗi cũ)
"""
import importlib.util
import os
import select
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

sys.dont_write_bytecode = True
SOCK = os.environ.get("LS_SANDBOX_SOCKET")
HERE = Path(__file__).resolve().parent
SQL = Path(os.environ.get("LS_SQL_DIR", HERE.parent / "database" / "migrations" / "mysql"))
DB = "ls_t_shop"
GUARD = "ls_migration_guard"
spec = importlib.util.spec_from_file_location("db_migrate", HERE / "db_migrate.py")
dm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(dm)
UP = [k for k in dm.SCRIPTS if k[0] == "V"]
DOWN = [k for k in dm.SCRIPTS if k[0] == "U"]


def sql(q, db=None, check=True):
    p = subprocess.run(["mysql", "--no-defaults", "-uroot", "--socket=" + SOCK, "-BN", "--default-character-set=utf8mb4"]
                       + ([db] if db else []), input=q.encode(), capture_output=True)
    if check and p.returncode:
        raise AssertionError(p.stderr.decode())
    return p.stdout.decode()


BASE = """
CREATE TABLE product (id BIGINT PRIMARY KEY, name VARCHAR(50));
CREATE TABLE orders (id BIGINT PRIMARY KEY, order_code VARCHAR(50), total_amount DECIMAL(19,2));
CREATE TABLE orderitem (id BIGINT PRIMARY KEY, order_id BIGINT, price DECIMAL(19,2), line_total DECIMAL(19,2),
  CONSTRAINT fk_oi FOREIGN KEY (order_id) REFERENCES orders(id));
CREATE TABLE payment (id BIGINT PRIMARY KEY, amount DECIMAL(19,2));
CREATE TABLE otp_verification (id BIGINT PRIMARY KEY, email VARCHAR(100), otp_code VARCHAR(10));
CREATE TABLE voucher (id BIGINT PRIMARY KEY, code VARCHAR(50));
INSERT INTO product VALUES (1,'Máy tính xách tay');
INSERT INTO orders VALUES (1,'A1',10),(2,'A2',20);
INSERT INTO orderitem VALUES (1,1,10,10),(2,2,20,20);
INSERT INTO payment VALUES (1,10);
INSERT INTO otp_verification VALUES (1,'khach@example.test','123456');
"""
# Dữ liệu gốc đọc theo CỘT CỐ ĐỊNH (SELECT * sẽ đổi khi V5AE_2 thêm cột NULL dù dữ liệu cũ không đổi)
OLD_DATA = ("SELECT id, order_code, total_amount FROM orders; SELECT id, order_id, price, line_total FROM orderitem; "
            "SELECT id, amount FROM payment; SELECT id, email, otp_code FROM otp_verification;")
NO_ROLLBACK = {"V5AE_2"}  # không có script U tương ứng: hoàn tác = khôi phục bản sao lưu
FULL = """
ALTER TABLE orderitem ADD unit_cost DECIMAL(19,2), ADD list_unit_price DECIMAL(19,2), ADD regular_unit_price DECIMAL(19,2), ADD promotion_id BIGINT;
UPDATE orderitem SET unit_cost = 5, list_unit_price = 12;
ALTER TABLE orders ADD CONSTRAINT uk_orders_order_code UNIQUE (order_code);
CREATE TABLE checkout_idempotency (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT, idem_key VARCHAR(64), request_hash VARCHAR(64),
  order_id BIGINT, created_at DATETIME(6), CONSTRAINT uk_checkout_idem_user_key UNIQUE (user_id, idem_key));
INSERT INTO checkout_idempotency (user_id, idem_key) VALUES (1,'k');
CREATE TABLE promotion_campaign (id BIGINT PRIMARY KEY, name VARCHAR(50));
CREATE TABLE promotion_target (campaign_id BIGINT, target_type VARCHAR(20), target_id BIGINT, PRIMARY KEY (campaign_id,target_type,target_id),
  CONSTRAINT fk_promotion_target_campaign FOREIGN KEY (campaign_id) REFERENCES promotion_campaign(id));
CREATE TABLE promotion_usage (id BIGINT AUTO_INCREMENT PRIMARY KEY, campaign_id BIGINT, order_id BIGINT,
  CONSTRAINT uk_promotion_usage_campaign_order UNIQUE (campaign_id, order_id));
INSERT INTO promotion_campaign VALUES (1,'KM'); INSERT INTO promotion_target VALUES (1,'PRODUCT',1);
INSERT INTO promotion_usage (campaign_id, order_id) VALUES (1,1);
CREATE TABLE payment_transaction (id BIGINT AUTO_INCREMENT PRIMARY KEY, transaction_id VARCHAR(100), CONSTRAINT uk_payment_transaction_txn UNIQUE (transaction_id));
INSERT INTO payment_transaction (transaction_id) VALUES ('T1');
ALTER TABLE voucher ADD visibility VARCHAR(20) NULL;
CREATE TABLE user_voucher (id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT, voucher_id BIGINT, assigned_at DATETIME(6),
  CONSTRAINT uk_user_voucher_user_voucher UNIQUE (user_id, voucher_id));
INSERT INTO user_voucher (user_id, voucher_id, assigned_at) VALUES (1,1,NOW(6));
"""


def dump():
    """Toàn bộ nội dung database (cả thủ tục) dưới dạng văn bản – chuẩn "không đổi gì" nghiêm ngặt nhất."""
    return subprocess.run(["mysqldump", "--no-defaults", "-uroot", "--socket=" + SOCK, "--skip-dump-date", "--routines", "--triggers", DB],
                          capture_output=True, check=True).stdout


def interactive(*cmds):
    """Gõ lệnh vào mysql client THẬT chạy trên terminal giả (isatty) – đúng như người vận hành dùng source."""
    import pty
    pid, fd = pty.fork()
    if pid == 0:
        os.environ["TERM"] = "dumb"
        os.execvp("mysql", ["mysql", "--no-defaults", "-uroot", "--socket=" + SOCK, DB])
    buf = b""

    def read_until(marker, limit=20):
        nonlocal buf
        start, end = len(buf), time.time() + limit
        while time.time() < end and marker not in buf[start:]:
            if select.select([fd], [], [], 0.2)[0]:
                try:
                    buf += os.read(fd, 65536)
                except OSError:
                    return
    read_until(b"mysql> ")
    for i, cmd in enumerate(cmds):
        os.write(fd, (cmd + "\n").encode())
        os.write(fd, f"SELECT CONCAT('done','_{i}');\n".encode())
        read_until(f"done_{i} ".encode())
    os.write(fd, b"exit\n")
    read_until(b"Bye", 5)
    os.waitpid(pid, 0)
    return buf.decode(errors="replace")


def batch(file, pre="", *extra):
    p = subprocess.run(["mysql", "--no-defaults", "-uroot", "--socket=" + SOCK, *extra, DB],
                       input=pre.encode() + file.read_bytes(), capture_output=True)
    return p.returncode, (p.stdout + p.stderr).decode(errors="replace")


def path(name):
    return SQL / dm.SCRIPTS[name][0]


@unittest.skipUnless(SOCK, "cần LS_SANDBOX_SOCKET")
class Sandbox(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if sql("SELECT @@port").strip() == "3306" or sql("SHOW DATABASES LIKE 'laptopstore\\_db'").strip():
            raise RuntimeError("TỪ CHỐI: đây không phải MySQL sandbox (cổng 3306 hoặc có laptopstore_db)")

    def setUp(self):
        sql(f"DROP DATABASE IF EXISTS {DB}; DROP DATABASE IF EXISTS {GUARD}; CREATE DATABASE {DB} CHARACTER SET utf8mb4;")
        sql(BASE, DB)

    def tearDown(self):
        sql(f"DROP DATABASE IF EXISTS {DB}; DROP DATABASE IF EXISTS {GUARD};")
        left = sql("SHOW DATABASES LIKE 'ls\\_restore\\_check%'")
        self.assertEqual("", left, "không để lại database tạm")


class DirectClient(Sandbox):
    """Người vận hành bỏ qua công cụ và chạy thẳng file .sql: MỌI chế độ của mysql client đều không được đổi gì."""
    VARS = {"không khai biến": "", "sai DB": "SET @target_db='laptopstore_db';", "gõ nhầm DB": "SET @target_db='ls_t_shopp';",
            "đúng DB + biến tự khai cũ": f"SET @target_db='{DB}', @backup_verified='YES', @i_understand_data_loss='YES';",
            "run_id bịa": f"SET @target_db='{DB}', @ls_run_id='00000000000000000000000000000000';"}

    def scripts(self):
        for n in UP:
            yield n, ""
        for n in DOWN:
            yield n, FULL

    def test_interactive_source_changes_nothing(self):
        for name, extra in self.scripts():
            self.setUp()
            if extra:
                sql(extra, DB)
            before = dump()
            for label, pre in self.VARS.items():
                with self.subTest(name, case=label):
                    out = interactive(*( [pre] if pre else []), f"source {path(name)}")
                    self.assertIn("ERROR", out)
                    self.assertNotRegex(out, r"\| [VU]\d[A-Z]+(_\d)? (APPLIED|DONE)")
                    self.assertEqual(before, dump())

    def test_batch_changes_nothing_and_exits_nonzero(self):
        for name, extra in self.scripts():
            self.setUp()
            if extra:
                sql(extra, DB)
            before = dump()
            for label, pre in self.VARS.items():
                for flags in ((), ("--force",)):
                    with self.subTest(name, case=label, flags=flags):
                        code, out = batch(path(name), pre, *flags)
                        # `mysql --force` LUÔN thoát mã 0 (hành vi của client): chỉ lỗi in ra và database là bằng chứng
                        if not flags:
                            self.assertNotEqual(0, code, out)
                        self.assertIn("ERROR", out)
                        self.assertEqual(before, dump())

    def test_unusable_approvals_are_refused(self):
        """Có bảng phê duyệt nhưng dòng hết hạn / đã dùng / của script khác / DB khác / máy chủ khác / không chấp nhận mất dữ liệu."""
        good = dict(run_id="r" * 32, script="U5A", target_db=DB, server_uuid=sql("SELECT @@server_uuid").strip(), acc=1,
                    expires="NOW(6) + INTERVAL 5 MINUTE", used="NULL")
        cases = {"hết hạn": {"expires": "NOW(6) - INTERVAL 1 SECOND"}, "đã dùng": {"used": "NOW(6)"}, "script khác": {"script": "U4F"},
                 "DB khác": {"target_db": "khac"}, "máy chủ khác": {"server_uuid": "x"}, "không chấp nhận mất dữ liệu": {"acc": 0}}
        sql(FULL, DB)
        before = dump()
        for label, change in cases.items():
            with self.subTest(label):
                g = {**good, **change}
                self.approval_table()
                sql(f"DELETE FROM {GUARD}.approval; INSERT INTO {GUARD}.approval VALUES ('{g['run_id']}','{g['script']}','{g['target_db']}',"
                    f"'{g['server_uuid']}','f','{'0'*64}',NOW(6),{g['acc']},'t',NOW(6),{g['expires']},{g['used']});")
                out = interactive(f"SET @target_db='{DB}', @ls_run_id='{g['run_id']}';", f"source {path('U5A')}")
                self.assertIn("__STOP__", out)
                self.assertEqual(before, dump())

    def test_control_valid_approval_works_once_in_interactive_client(self):
        """Đối chứng dương: cùng cách gõ lệnh đó, có phê duyệt hợp lệ thì script CHẠY được – và chỉ một lần."""
        self.approval_table()
        sql(f"INSERT INTO {GUARD}.approval VALUES ('{'r'*32}','V5A_2','{DB}',@@server_uuid,'f','{'0'*64}',NOW(6),0,'t',NOW(6),NOW(6) + INTERVAL 5 MINUTE,NULL);")
        go = (f"SET @target_db='{DB}', @ls_run_id='{'r'*32}';", f"source {path('V5A_2')}")
        self.assertIn("V5A_2 APPLIED: them cot=3", interactive(*go))
        self.assertIn("__STOP__khong_co_phe_duyet_hop_le", interactive(*go))

    @staticmethod
    def approval_table():
        sql(f"CREATE DATABASE IF NOT EXISTS {GUARD}; CREATE TABLE IF NOT EXISTS {GUARD}.approval (run_id CHAR(32) PRIMARY KEY, "
            "script VARCHAR(20), target_db VARCHAR(64), server_uuid CHAR(36), backup_file VARCHAR(255), backup_sha256 CHAR(64), "
            "restore_verified_at DATETIME(6), accept_data_loss TINYINT, created_by VARCHAR(288), created_at DATETIME(6), "
            "expires_at DATETIME(6), used_at DATETIME(6));")


class Tool(Sandbox):
    def setUp(self):
        super().setUp()
        self.dir = Path(tempfile.mkdtemp(prefix="lsbk_"))
        self.addCleanup(shutil.rmtree, self.dir, True)

    def run_tool(self, cmd, script, *extra, db=DB, confirm=None, accept=True):
        args = [sys.executable, str(HERE / "db_migrate.py"), cmd] + ([script] if script else []) + ["--db", db, "--socket", SOCK, "--user", "root"]
        if cmd != "check":
            args += ["--confirm-db", confirm or db, "--backup-dir", str(self.dir)]
        if cmd == "rollback" and accept:
            args += ["--accept-data-loss", f"XOA DU LIEU {script} TRONG {db}"]
        p = subprocess.run(args + list(extra), capture_output=True)
        return p.returncode, (p.stdout + p.stderr).decode(errors="replace")

    def refused(self, *a, **k):
        before = dump()
        code, out = self.run_tool(*a, **k)
        self.assertEqual(2, code, out)
        self.assertEqual(before, dump())
        return out

    def fake_bin(self, tool, body):
        d = Path(tempfile.mkdtemp(prefix="lsbin_"))
        self.addCleanup(shutil.rmtree, d, True)
        for t in ("mysql", "mysqldump"):
            f = d / t
            f.write_text("#!/bin/bash\n" + (body if t == tool else f'exec {shutil.which(t)} "$@"\n'))
            f.chmod(f.stat().st_mode | stat.S_IEXEC)
        return ("--mysql-bin", str(d))

    def test_happy_path_then_repeat_then_rollback(self):
        data = sql(OLD_DATA, DB)
        for n in UP:
            code, out = self.run_tool("apply", n)
            self.assertEqual(0, code, out)
            self.assertIn("APPLIED", out)
        for n in UP:
            before = dump()
            code, out = self.run_tool("apply", n)
            self.assertEqual(0, code, out)
            self.assertIn("ALREADY_PRESENT", out)
            self.assertEqual(before, dump())
        code, out = self.run_tool("check", None)
        self.assertEqual((0, 0), (code, out.count("THIEU")), out)
        for n in reversed(DOWN):
            self.refused("rollback", n, accept=False)
            code, out = self.run_tool("rollback", n)
            self.assertEqual(0, code, out)
        self.assertEqual(data, sql(OLD_DATA, DB))
        out = self.run_tool("check", None)[1]
        self.assertEqual(len(UP) - len(NO_ROLLBACK), out.count("THIEU"), out)
        self.assertIn("OK    V5AE_2", out)
        self.assertEqual("", sql(f"SELECT run_id FROM {GUARD}.approval WHERE used_at IS NULL OR expires_at > NOW(6)"), "không còn phê duyệt sống")

    def test_wrong_or_mistyped_target(self):
        self.refused("apply", "V5A_1", db="ls_t_shopp")
        self.refused("apply", "V5A_1", confirm="ls_t_shopp")
        self.refused("apply", "V5A_1", db="mysql")
        self.refused("apply", "V5A_1", db="laptopstore_db")
        self.refused("apply", "V5A_1", db="LaptopStore_DB")
        self.refused("apply", "V5A_1", "--production-approval", "yes", db="laptopstore_db")
        self.refused("apply", "V5A_1", db="x`; DROP DATABASE y")
        sql("CREATE DATABASE ls_t_other")
        self.addCleanup(sql, "DROP DATABASE ls_t_other")
        self.refused("apply", "V5A_1", db="ls_t_other")

    def test_backup_missing_or_bad(self):
        real = shutil.which("mysqldump")
        out_file = 'for a in "$@"; do case $a in --result-file=*) F="${a#*=}";; esac; done\n'
        cases = {"mysqldump lỗi": "exit 2\n", "không có file": "exit 0\n",
                 "file rỗng": out_file + ': > "$F"\n',
                 "bị cắt cụt": out_file + f'{real} "$@"; head -c 1500 "$F" > "$F.x"; mv "$F.x" "$F"\n',
                 "không khôi phục được": out_file + f'{real} "$@"; sed -i "s/^INSERT INTO .orders. /INSERT INTO khong_co /" "$F"\n',
                 "thiếu dữ liệu": out_file + f'{real} "$@"; sed -i "/^INSERT INTO .payment. /d" "$F"\n',
                 "sai dữ liệu": out_file + f'{real} "$@"; sed -i "s/(1,10.00)/(1,99.00)/" "$F"\n'}
        for label, body in cases.items():
            for cmd, script in (("apply", "V5A_2"), ("rollback", "U5A")):
                with self.subTest(label, cmd=cmd):
                    self.refused(cmd, script, *self.fake_bin("mysqldump", body))
        self.assertEqual("", sql(f"SHOW DATABASES LIKE '{GUARD}'"), "không có phê duyệt nào được cấp")
        repo = HERE.parent / "target" / "lsbk_in_repo"
        repo.mkdir(parents=True, exist_ok=True)
        self.addCleanup(shutil.rmtree, repo, True)
        self.dir = repo
        if (HERE.parent / ".git").exists():
            self.refused("apply", "V5A_2")
        self.dir = Path("/khong/ton/tai")
        self.refused("apply", "V5A_2")

    def test_connection_in_use(self):
        p = subprocess.Popen(["mysql", "--no-defaults", "-uroot", "--socket=" + SOCK, DB], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL)
        try:
            p.stdin.write(b"SELECT SLEEP(60);\n")
            p.stdin.flush()
            time.sleep(0.5)
            self.assertIn("kết nối khác", self.refused("apply", "V5A_1"))
        finally:
            for i in sql(f"SELECT ID FROM information_schema.PROCESSLIST WHERE DB='{DB}'").split():
                sql(f"KILL {i}")
            p.kill()
            p.wait()

    def test_partial_tables_and_missing_unique(self):
        sql("CREATE TABLE promotion_campaign LIKE product; CREATE TABLE checkout_idempotency (id BIGINT PRIMARY KEY, user_id BIGINT, idem_key VARCHAR(64));"
            "CREATE TABLE payment_transaction (id BIGINT PRIMARY KEY, transaction_id VARCHAR(100));"
            "ALTER TABLE orderitem ADD promotion_id BIGINT;", DB)
        for n in UP:
            code, out = self.run_tool("apply", n)
            self.assertEqual(0, code, out)
        self.assertEqual(0, self.run_tool("check", None)[1].count("THIEU"))

    def test_duplicates_stop_without_change(self):
        sql("UPDATE orders SET order_code='A1'; CREATE TABLE checkout_idempotency (id BIGINT PRIMARY KEY, user_id BIGINT, idem_key VARCHAR(64));"
            "INSERT INTO checkout_idempotency VALUES (1,1,'k'),(2,1,'k'); CREATE TABLE promotion_usage (id BIGINT PRIMARY KEY, campaign_id BIGINT, order_id BIGINT);"
            "INSERT INTO promotion_usage VALUES (1,1,1),(2,1,1);"
            "CREATE TABLE payment_transaction (id BIGINT PRIMARY KEY, transaction_id VARCHAR(100)); INSERT INTO payment_transaction VALUES (1,'T'),(2,'T');", DB)
        for n, msg in (("V4E_2", "order_code_trung"), ("V4F_1", "idempotency_co_cap_trung"), ("V5A_1", "usage_co_cap_trung"),
                       ("V5AE_1", "payment_transaction_co_ma_trung")):
            with self.subTest(n):
                self.assertIn("__STOP__", (out := self.refused("apply", n)))
                self.assertIn(msg, out)

    def test_error_in_the_middle_is_reported_as_failure_and_stops(self):
        """Bảng trùng tên nhưng sai cấu trúc làm khóa ngoại lỗi: câu sau lỗi không chạy; mã 2/3 theo thực tế đọc lại từ database."""
        sql("CREATE TABLE promotion_campaign (khac INT);", DB)  # bảng trùng tên, sai cấu trúc → khóa ngoại của promotion_target lỗi
        code, out = self.run_tool("apply", "V5A_1")
        self.assertEqual(2, code, out)  # lỗi ngay câu DDL đầu tiên có hiệu lực → đọc lại thấy database giống hệt
        self.assertEqual("", sql("SHOW TABLES LIKE 'promotion_usage'", DB), "không chạy tiếp câu sau lỗi")
        sql("DROP TABLE promotion_campaign; CREATE TABLE promotion_usage (id BIGINT, campaign_id BIGINT, order_id BIGINT); "
            "CREATE TABLE promotion_campaign (khac INT);", DB)
        code, out = self.run_tool("apply", "V5A_1")  # thêm UNIQUE xong rồi mới lỗi → phải là mã 3 + chỉ ra bản sao lưu
        self.assertEqual(3, code, out)
        self.assertIn("Bản sao lưu đã kiểm chứng", out)
        self.assertEqual("", sql("SHOW TABLES LIKE 'promotion_target'", DB))

    def test_lost_connection_is_never_reported_as_unchanged(self):
        real = shutil.which("mysql")
        flag = self.dir / "cut"
        body = (f'if [ -e {flag} ]; then echo "ERROR 2002 cut" >&2; exit 1; fi\nIN=$(mktemp); cat > $IN\n'
                f'if grep -q "CREATE PROCEDURE" $IN && ! grep -q "Dump completed" $IN; then touch {flag}; fi\n{real} "$@" < $IN; C=$?; rm -f $IN; exit $C\n')
        code, out = self.run_tool("apply", "V5A_2", *self.fake_bin("mysql", body))
        self.assertEqual(3, code, out)

    def test_dry_run_and_check_change_nothing(self):
        before = dump()
        self.assertEqual(0, self.run_tool("apply", "V5A_1", "--dry-run")[0])
        self.assertEqual(0, self.run_tool("check", None)[0])
        self.assertEqual(before, dump())
        self.assertEqual([], list(self.dir.iterdir()))
        self.assertEqual("", sql(f"SHOW DATABASES LIKE '{GUARD}'"))

    def test_tampered_script_is_refused(self):
        fake = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, fake, True)
        shutil.copytree(dm.SQL_DIR, fake / "database/migrations/mysql")
        (fake / "scripts").mkdir()
        shutil.copy(HERE / "db_migrate.py", fake / "scripts")
        f = fake / "database/migrations/mysql" / dm.SCRIPTS["V5A_2"][0]
        before = dump()

        def go():
            return subprocess.run([sys.executable, str(fake / "scripts/db_migrate.py"), "apply", "V5A_2", "--db", DB, "--confirm-db", DB,
                                   "--backup-dir", str(self.dir), "--socket", SOCK, "--user", "root"], capture_output=True).returncode
        f.write_bytes(f.read_bytes() + b"DROP TABLE orders;\n")
        self.assertEqual(2, go())
        self.assertEqual(before, dump())
        lf = (dm.SQL_DIR / f.name).read_bytes().replace(b"\r\n", b"\n")  # working tree có thể đã là CRLF (checkout Windows)
        f.write_bytes(lf.replace(b"\n", b"\r\n"))  # git trên Windows đổi CRLF: vẫn hợp lệ
        self.assertEqual(0, go())

    def test_no_password_in_output_or_arguments(self):
        self.assertNotIn("password", subprocess.run([sys.executable, str(HERE / "db_migrate.py"), "apply", "--help"], capture_output=True).stdout.decode().lower())


# ----------------------------------------------------------------------------------------------------------------------
# [V5AE_2] Sáu cột cũ cho SchemaReadinessGuard
# ----------------------------------------------------------------------------------------------------------------------
V5AE2 = "V5AE_2"
V5AE2_FILE = SQL / "V5AE_2__schema_readiness_legacy_columns.sql"
# Đúng như đã thêm tay vào MySQL chính thức / MySQL test
SIX_COLUMNS = """
ALTER TABLE orders ADD inventory_reserved TINYINT(1) NULL, ADD voucher_refunded TINYINT(1) NULL;
ALTER TABLE otp_verification ADD order_id BIGINT NULL;
ALTER TABLE payment ADD received_amount DECIMAL(19,2) NULL, ADD reconciliation_note VARCHAR(500) NULL, ADD simulated_demo TINYINT(1) NULL;
"""
COLS_Q = ("SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND "
          "CONCAT(TABLE_NAME,'.',COLUMN_NAME) IN ('orders.inventory_reserved','orders.voucher_refunded','otp_verification.order_id',"
          "'payment.received_amount','payment.reconciliation_note','payment.simulated_demo') ORDER BY 1,2;")
EXPECTED_COLS = ("orders\tinventory_reserved\ttinyint(1)\tYES\norders\tvoucher_refunded\ttinyint(1)\tYES\n"
                 "otp_verification\torder_id\tbigint\tYES\npayment\treceived_amount\tdecimal(19,2)\tYES\n"
                 "payment\treconciliation_note\tvarchar(500)\tYES\npayment\tsimulated_demo\ttinyint(1)\tYES\n")


class V5AE2Static(unittest.TestCase):
    """Không cần MySQL: đăng ký, mã băm, phạm vi câu lệnh của V5AE_2."""

    def test_registered_with_exact_postcheck_and_scope(self):
        file, cond, tables = dm.SCRIPTS[V5AE2]
        self.assertEqual(V5AE2_FILE.name, file)
        self.assertEqual({"orders", "otp_verification", "payment"}, tables)
        self.assertEqual(6, len(dm.V5AE_2_COLUMNS))
        self.assertTrue(cond.endswith("=6"))
        for t, c, types in dm.V5AE_2_COLUMNS:
            self.assertIn(f"TABLE_NAME='{t}' AND COLUMN_NAME='{c}'", cond)
        self.assertIn("IS_NULLABLE='YES'", cond)
        self.assertNotIn("U5AE_2", dm.SCRIPTS, "không có script hoàn tác cho V5AE_2")
        self.assertLess(list(dm.SCRIPTS).index("V5AE_1"), list(dm.SCRIPTS).index(V5AE2), "chạy sau V5AE_1")

    def test_manifest_matches_every_registered_script(self):
        for name in dm.SCRIPTS:
            with self.subTest(name):
                self.assertTrue(dm.script_text(name))  # ném Refused nếu sai mã băm

    def test_sql_scope_add_only(self):
        text = V5AE2_FILE.read_text("utf-8")
        code = "\n".join(line.split("--", 1)[0] for line in text.splitlines()).upper()
        for bad in ("DROP COLUMN", "DROP TABLE", "DELETE ", "TRUNCATE", "MODIFY ", "CHANGE ", "RENAME ", "INSERT ", "CREATE TABLE"):
            self.assertNotIn(bad, code)
        updates = [l.strip() for l in code.splitlines() if l.strip().startswith("UPDATE")]
        self.assertEqual(["UPDATE LS_MIGRATION_GUARD.APPROVAL SET USED_AT = NOW(6)"], updates, "chỉ ghi dấu đã dùng phê duyệt")
        import re
        added = re.findall(r"ALTER TABLE (\w+) ADD COLUMN (\w+) ([A-Z]+(?:\(\d+(?:,\d+)?\))?) NULL;", code)
        self.assertEqual([(t.upper(), c.upper(), ty[0].upper()) for t, c, ty in dm.V5AE_2_COLUMNS], added)
        self.assertEqual(6, code.count("ALTER TABLE"))
        for msg in re.findall(r"'(__(?:STOP|FAILED)__[^']*)'", text):
            self.assertLessEqual(len(msg), 64, msg)
        self.assertLessEqual(len("__STOP__V5AE_2_sai_kieu_payment__reconciliation_note"), 64)


class V5AE2Tool(Sandbox):
    """V5AE_2 qua db_migrate.py trên database thử nghiệm ls_t_shop (dùng lại tiện ích của Tool, không chạy lại test của Tool)."""
    run_tool = Tool.run_tool
    refused = Tool.refused

    def setUp(self):
        super().setUp()
        self.dir = Path(tempfile.mkdtemp(prefix="lsbk_"))
        self.addCleanup(shutil.rmtree, self.dir, True)

    def apply(self):
        return self.run_tool("apply", V5AE2)

    def test_missing_columns_are_added_without_touching_old_data(self):
        data = sql(OLD_DATA, DB)
        code, out = self.apply()
        self.assertEqual(0, code, out)
        self.assertIn("V5AE_2 APPLIED: them cot=6", out)
        self.assertIn("bảng thay đổi: orders, otp_verification, payment", out)
        self.assertEqual(EXPECTED_COLS, sql(COLS_Q, DB))
        self.assertEqual(data, sql(OLD_DATA, DB))
        self.assertEqual("0\n", sql("SELECT (SELECT COUNT(*) FROM orders WHERE inventory_reserved IS NOT NULL OR voucher_refunded IS NOT NULL)"
                                    " + (SELECT COUNT(*) FROM payment WHERE received_amount IS NOT NULL OR reconciliation_note IS NOT NULL"
                                    " OR simulated_demo IS NOT NULL) + (SELECT COUNT(*) FROM otp_verification WHERE order_id IS NOT NULL)", DB),
                         "không backfill")
        self.assertIn("OK    V5AE_2", self.run_tool("check", None)[1])
        self.assertEqual("", sql(f"SELECT run_id FROM {GUARD}.approval WHERE used_at IS NULL OR expires_at > NOW(6)"))

    def test_already_complete_schema_changes_nothing(self):
        """Như MySQL chính thức / MySQL test hiện nay: sáu cột đã thêm tay, đã có dữ liệu."""
        sql(SIX_COLUMNS + "UPDATE payment SET received_amount=10, reconciliation_note='TXN=T1', simulated_demo=0; "
                          "UPDATE orders SET inventory_reserved=1 WHERE id=1; UPDATE otp_verification SET order_id=1;", DB)
        self.assertIn("OK    V5AE_2", self.run_tool("check", None)[1])
        before = dump()
        code, out = self.apply()
        self.assertEqual(0, code, out)
        self.assertIn("V5AE_2 ALREADY_PRESENT: khong thay doi", out)
        self.assertIn("bảng thay đổi: không có", out)
        self.assertEqual(before, dump())

    def test_declared_bigint20_and_column_default_are_accepted(self):
        sql(SIX_COLUMNS.replace("BIGINT NULL", "BIGINT(20) NULL").replace("simulated_demo TINYINT(1) NULL", "simulated_demo TINYINT(1) NULL DEFAULT 0"), DB)
        before = dump()
        code, out = self.apply()
        self.assertEqual(0, code, out)
        self.assertIn("ALREADY_PRESENT", out)
        self.assertEqual(before, dump())

    def test_partial_schema_only_missing_columns_added(self):
        sql("ALTER TABLE payment ADD received_amount DECIMAL(19,2) NULL; ALTER TABLE orders ADD inventory_reserved TINYINT(1) NULL;"
            "UPDATE payment SET received_amount = 7.5; UPDATE orders SET inventory_reserved = 1;", DB)
        code, out = self.apply()
        self.assertEqual(0, code, out)
        self.assertIn("V5AE_2 APPLIED: them cot=4", out)
        self.assertEqual(EXPECTED_COLS, sql(COLS_Q, DB))
        self.assertEqual("7.50\n", sql("SELECT received_amount FROM payment", DB))
        self.assertEqual("1\n1\n", sql("SELECT inventory_reserved FROM orders ORDER BY id", DB))

    def test_repeat_runs_are_no_ops(self):
        self.assertEqual(0, self.apply()[0])
        for i in range(2):
            with self.subTest(lan=i + 2):
                before = dump()
                code, out = self.apply()
                self.assertEqual(0, code, out)
                self.assertIn("V5AE_2 ALREADY_PRESENT", out)
                self.assertEqual(before, dump())
        self.assertEqual("3\n", sql(f"SELECT COUNT(*) FROM {GUARD}.approval WHERE script='V5AE_2' AND used_at IS NOT NULL"))

    def test_incompatible_existing_column_stops_before_any_alter(self):
        cases = [
            ("orders__inventory_reserved", "ALTER TABLE orders ADD inventory_reserved INT NULL"),
            ("orders__voucher_refunded", "ALTER TABLE orders ADD voucher_refunded TINYINT(1) NOT NULL DEFAULT 0"),
            ("otp_verification__order_id", "ALTER TABLE otp_verification ADD order_id INT NULL"),
            ("otp_verification__order_id", "ALTER TABLE otp_verification ADD order_id BIGINT UNSIGNED NULL"),
            ("payment__received_amount", "ALTER TABLE payment ADD received_amount DECIMAL(10,2) NULL"),
            ("payment__received_amount", "ALTER TABLE payment ADD received_amount DOUBLE NULL"),
            ("payment__reconciliation_note", "ALTER TABLE payment ADD reconciliation_note VARCHAR(255) NULL"),
            ("payment__reconciliation_note", "ALTER TABLE payment ADD reconciliation_note TEXT NULL"),
            ("payment__simulated_demo", "ALTER TABLE payment ADD simulated_demo BIT(1) NULL"),
            ("payment__simulated_demo", "ALTER TABLE payment ADD simulated_demo TINYINT(1) AS (1) VIRTUAL"),
        ]
        for col, ddl in cases:
            with self.subTest(ddl):
                Sandbox.setUp(self)
                sql(ddl, DB)
                out = self.refused("apply", V5AE2)   # mã 2 + dump giống hệt: năm cột còn lại cũng KHÔNG được thêm
                self.assertIn(f"__STOP__V5AE_2_sai_kieu_{col}", out)

    def test_missing_table_stops(self):
        sql("DROP TABLE otp_verification;", DB)
        self.assertIn("__STOP__V5AE_2_thieu_bang", self.refused("apply", V5AE2))
        self.assertEqual("", sql("SHOW TABLES LIKE 'otp_verification'", DB), "không tự tạo bảng")

    def test_wrong_or_unconfirmed_database_is_refused(self):
        self.refused("apply", V5AE2, db="ls_t_shopp")
        self.refused("apply", V5AE2, confirm="ls_t_shopp")
        self.refused("apply", V5AE2, db="laptopstore_db")
        self.refused("apply", V5AE2, "--production-approval", "yes", db="laptopstore_db")
        sql("CREATE DATABASE ls_t_other")
        self.addCleanup(sql, "DROP DATABASE ls_t_other")
        self.refused("apply", V5AE2, db="ls_t_other")
        self.assertEqual("", sql(f"SHOW DATABASES LIKE '{GUARD}'"), "không cấp phê duyệt nào")

    def test_failure_after_first_alters_is_reported_as_changed(self):
        """Câu ALTER thứ năm vượt giới hạn 65 535 byte/dòng: bốn cột đầu đã thêm → mã 3 kèm bản sao lưu, không chạy tiếp."""
        sql("ALTER TABLE payment ADD filler VARCHAR(16000) CHARACTER SET utf8mb4 NULL;", DB)
        code, out = self.apply()
        self.assertEqual(3, code, out)
        self.assertIn("Bản sao lưu đã kiểm chứng", out)
        self.assertEqual("", sql("SHOW COLUMNS FROM payment LIKE 'simulated_demo'", DB), "dừng ở câu lỗi")


class V5AE2Direct(Sandbox):
    """Chạy thẳng file V5AE_2 bằng mysql client: chỉ phê duyệt hợp lệ, đúng script, đúng DB, còn hạn mới chạy – và chỉ một lần."""
    RID = "v" * 32

    def approve(self, script=V5AE2, target=DB, expires="NOW(6) + INTERVAL 5 MINUTE"):
        DirectClient.approval_table()
        sql(f"DELETE FROM {GUARD}.approval; INSERT INTO {GUARD}.approval VALUES ('{self.RID}','{script}','{target}',@@server_uuid,'f',"
            f"'{'0' * 64}',NOW(6),0,'t',NOW(6),{expires},NULL);")

    def go(self, target=DB):
        return interactive(f"SET @target_db='{target}', @ls_run_id='{self.RID}';", f"source {V5AE2_FILE}")

    def test_no_or_unusable_approval_changes_nothing(self):
        before = dump()
        for flags in ((), ("--force",)):
            code, out = batch(V5AE2_FILE, f"SET @target_db='{DB}';", *flags)
            self.assertIn("ERROR", out)
            self.assertEqual(before, dump())
        for label, kw in {"script khác": {"script": "V5AE_1"}, "DB khác": {"target": "ls_t_other"},
                          "hết hạn": {"expires": "NOW(6) - INTERVAL 1 SECOND"}}.items():
            with self.subTest(label):
                self.approve(**kw)
                self.assertIn("__STOP__khong_co_phe_duyet_hop_le", self.go())
                self.assertEqual(before, dump())
        with self.subTest("@target_db khác DB đang kết nối"):
            self.approve()
            self.assertIn("__STOP__hay_SET_target_db", self.go(target="ls_t_shopp"))
            self.assertEqual(before, dump())

    def test_control_valid_approval_works_exactly_once(self):
        self.approve()
        self.assertIn("V5AE_2 APPLIED: them cot=6", self.go())
        self.assertEqual(EXPECTED_COLS, sql(COLS_Q, DB))
        after = dump()
        self.assertIn("__STOP__khong_co_phe_duyet_hop_le", self.go())
        self.assertEqual(after, dump())


if __name__ == "__main__":
    unittest.main(verbosity=2)
