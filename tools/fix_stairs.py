import re
from pathlib import Path

path = Path("tools/hand_blueprints.py")
text = path.read_text(encoding="utf-8")
text = text.replace(', "V")', ', "S")')

def sill(match):
    body = match.group(1)
    parts = [part.strip() for part in body.split(",")]
    if len(parts) >= 2 and parts[1] == "1":
        return match.group(0).replace(', "S")', ', "V")')
    return match.group(0)

text = re.sub(r"g\.set\(([^)]*)\)", sill, text)
path.write_text(text, encoding="utf-8")
print("ok")
