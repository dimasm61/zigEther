#!/usr/bin/env python3
"""Проверка шаблона QR-страницы: каждый {{placeholder}} должен быть подставлен.

Зачем: незаполненный плейсхолдер внутри <script> — это не пустое место в тексте,
а синтаксическая ошибка, которая убивает весь скрипт страницы. Внешне страница
остаётся (её отрендерил сервер), но перестают работать переключение страниц,
обновление состояния и скрытие кнопок — и это легко не заметить по скриншоту.

Запуск: python3 scripts/check_web.py   (из корня репозитория)
Код возврата 1, если есть неподставленные плейсхолдеры или неизвестные строки.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
HTML = ROOT / "app/src/main/res/raw/web.html"
PAGE_JAVA = ROOT / "app/src/main/java/io/github/dimasm61/zigether/WebPage.java"
STRINGS = ROOT / "app/src/main/res/values/strings.xml"


def main() -> int:
    html = HTML.read_text(encoding="utf-8")
    java = PAGE_JAVA.read_text(encoding="utf-8")
    strings = {e.get("name") for e in ET.parse(STRINGS).getroot()}

    used = set(re.findall(r"\{\{([a-z0-9_]+)\}\}", html))
    produced = set(re.findall(r'v\.put\("([a-z0-9_]+)"', java))
    produced |= set(re.findall(r'label\(c, v, "([a-z0-9_]+)"', java))

    missing = sorted(p for p in used if p not in produced and p not in strings)
    # строки, на которые ссылается WebPage, но которых нет в strings.xml
    java_strings = set(re.findall(r"R\.string\.([a-z0-9_]+)", java))
    orphan = sorted(s for s in java_strings if s not in strings)

    # отдельно: плейсхолдеры в контексте JS — ошибка дороже, чем в тексте
    js_blocks = re.findall(r"<script[^>]*>(.*?)</script>", html, re.S)
    in_js = sorted({p for b in js_blocks for p in re.findall(r"\{\{([a-z0-9_]+)\}\}", b)})

    print(f"плейсхолдеров: {len(used)}, из них в <script>: {len(in_js)}")
    if missing:
        print("НЕ ПОДСТАВЛЯЮТСЯ: " + ", ".join(missing))
    if orphan:
        print("НЕТ В strings.xml (R.string.*): " + ", ".join(orphan))
    if not missing and not orphan:
        print("OK: все плейсхолдеры разрешаются")
        return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
