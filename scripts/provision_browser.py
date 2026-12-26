"""Provision a browser login for an operator-verified merchant in local Compose."""
import getpass
import hashlib
import re
import secrets
import subprocess
import sys
import uuid
import warnings


def main():
    if not sys.stdin.isatty():
        raise SystemExit("Use an interactive terminal.")
    warnings.simplefilter("error", getpass.GetPassWarning)
    merchant = uuid.UUID(input("Verified merchant UUID: ").strip())
    username = input("Username: ").strip().lower()
    if not re.fullmatch(r"[a-z0-9][a-z0-9._-]{2,63}", username):
        raise SystemExit("Invalid username.")
    password = getpass.getpass("New password: ")
    if not 15 <= len(password.encode("utf-16-le")) // 2 <= 256 or not password.strip():
        raise SystemExit("Use a nonblank password of 15 to 256 characters.")
    if password != getpass.getpass("Confirm password: "):
        raise SystemExit("Passwords do not match.")

    salt = secrets.token_bytes(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 600000)
    # Only canonical UUIDs, validated usernames and hexadecimal hash data enter SQL.
    sql = f"""INSERT INTO merchant_accounts(merchant_id, username, password_hash)
              SELECT merchant_id, '{username}', '{(salt + digest).hex()}'
              FROM merchant_api_keys WHERE merchant_id = '{merchant}'
              ON CONFLICT DO NOTHING RETURNING merchant_id;"""
    result = subprocess.run(["docker", "compose", "exec", "-T", "postgres", "sh", "-c",
                             'exec psql -XqAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d payment_service'],
                            input=sql, text=True, capture_output=True, timeout=20)
    if result.returncode or result.stdout.strip() != str(merchant):
        raise SystemExit("Provisioning unconfirmed. Check the merchant, existing accounts and database.")
    print("Browser account provisioned.")


if __name__ == "__main__":
    main()
