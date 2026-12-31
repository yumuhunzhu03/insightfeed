#!/usr/bin/env python3
"""Create a new, restricted env file. Never overwrite or print secrets."""
import os
from pathlib import Path
import secrets, sys
path = Path(sys.argv[1] if len(sys.argv) > 1 else ".env")
values = {
    "DB_NAME":"insightfeed", "DB_USERNAME":"insightfeed",
    "DB_PASSWORD":secrets.token_hex(24), "DB_ROOT_PASSWORD":secrets.token_hex(24),
    "INSIGHTFEED_ADMIN_TOKEN":secrets.token_urlsafe(36),
    "LLM_ENABLED":"false", "LLM_AUTO_ENRICH":"false", "LLM_QUEUE_ENABLED":"false", "FETCH_SCHEDULING_ENABLED":"false",
    "LLM_DAILY_MAX_REQUESTS":"20", "LLM_DAILY_MAX_RESERVED_TOKENS":"500000",
    "LLM_MAX_OUTPUT_TOKENS":"256", "LLM_BATCH_LIMIT":"1",
}
with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as f:
    for k,v in values.items(): f.write(f"{k}={v}\n")
print(f"Created restricted {path}; do not commit it.")
