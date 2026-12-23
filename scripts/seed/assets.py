"""Files the courses need and nobody records: article PDFs, cover images and the sample data of the assignments."""
import io
import logging
import os
import pathlib
import random
import textwrap

from fpdf import FPDF
from PIL import Image, ImageDraw, ImageFont

logging.getLogger("fontTools").setLevel(logging.ERROR)  # the font subsetter warns about tables it drops

_FONT_DIRS = [os.environ.get("SEED_FONT_DIR", ""), "C:/Windows/Fonts", "/usr/share/fonts/truetype/dejavu",
              "/Library/Fonts", "/System/Library/Fonts/Supplemental"]
_REGULAR = ("arial.ttf", "DejaVuSans.ttf", "Arial.ttf")
_BOLD = ("arialbd.ttf", "DejaVuSans-Bold.ttf", "Arial Bold.ttf")
_MONO = ("consola.ttf", "DejaVuSansMono.ttf", "Courier New.ttf")


def _font(names) -> str:
    for d in _FONT_DIRS:
        for n in names:
            p = pathlib.Path(d) / n
            if d and p.exists():
                return str(p)
    raise SystemExit(f"No font with Vietnamese support found (looked for {names}); set SEED_FONT_DIR")


def article_pdf(title: str, body: str) -> bytes:
    """Renders the lesson body: `## ` headings, `- ` bullets, ``` code blocks and plain paragraphs."""
    pdf = FPDF(format="A4")
    pdf.set_margins(20, 20, 20)
    pdf.set_auto_page_break(True, margin=20)
    pdf.add_font("body", "", _font(_REGULAR))
    pdf.add_font("body", "B", _font(_BOLD))
    pdf.add_font("code", "", _font(_MONO))
    pdf.add_page()
    pdf.set_font("body", "B", 20)
    pdf.multi_cell(0, 10, title, new_x="LMARGIN", new_y="NEXT")
    pdf.ln(4)
    in_code = False
    for raw in body.splitlines():
        line = raw.rstrip()
        if line.strip().startswith("```"):
            in_code = not in_code
            pdf.ln(2)
            continue
        if in_code:
            pdf.set_font("code", "", 10)
            pdf.set_fill_color(243, 244, 246)
            pdf.multi_cell(0, 5.5, line or " ", fill=True, new_x="LMARGIN", new_y="NEXT")
        elif line.startswith("## "):
            pdf.ln(3)
            pdf.set_font("body", "B", 14)
            pdf.multi_cell(0, 8, line[3:], new_x="LMARGIN", new_y="NEXT")
        elif line.startswith("- "):
            pdf.set_font("body", "", 11.5)
            pdf.set_x(24)
            pdf.multi_cell(0, 6.5, "• " + line[2:].replace("`", ""), new_x="LMARGIN", new_y="NEXT")
        elif line.strip() and line[0].isdigit() and line[1:3] == ". ":
            pdf.set_font("body", "", 11.5)
            pdf.set_x(24)
            pdf.multi_cell(0, 6.5, line.replace("`", ""), new_x="LMARGIN", new_y="NEXT")
        elif line.strip():
            pdf.set_font("body", "", 11.5)
            pdf.multi_cell(0, 6.5, line.replace("`", ""), new_x="LMARGIN", new_y="NEXT")
        else:
            pdf.ln(2)
    return bytes(pdf.output())


_PALETTES = [((15, 76, 129), (56, 189, 248)), ((91, 33, 182), (167, 139, 250)), ((6, 95, 70), (52, 211, 153)),
             ((154, 52, 18), (251, 146, 60)), ((30, 41, 59), (100, 116, 139))]


def cover_png(title: str, subtitle: str, index: int) -> bytes:
    w, h = 1280, 720
    top, bottom = _PALETTES[index % len(_PALETTES)]
    img = Image.new("RGB", (w, h))
    px = ImageDraw.Draw(img)
    for y in range(h):
        t = y / h
        px.line([(0, y), (w, y)], fill=tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)))
    big = ImageFont.truetype(_font(_BOLD), 76)
    small = ImageFont.truetype(_font(_REGULAR), 38)
    y = 190
    for part in textwrap.wrap(title, width=22)[:4]:
        px.text((90, y), part, font=big, fill="white")
        y += 96
    px.text((90, h - 120), subtitle, font=small, fill=(255, 255, 255))
    out = io.BytesIO()
    img.save(out, "PNG")
    return out.getvalue()


def scores_csv() -> bytes:
    rng = random.Random(7)
    family = ["Nguyễn", "Trần", "Lê", "Phạm", "Võ", "Đặng", "Bùi", "Hoàng"]
    given = ["An", "Bình", "Chi", "Dũng", "Giang", "Hà", "Khoa", "Linh", "Minh", "Ngọc", "Phúc", "Quân"]
    lines = ["name,score"]
    for i in range(30):
        score = "" if i in (6, 21) else f"{rng.choice(range(40, 101)) / 10:.1f}"
        lines.append(f"{rng.choice(family)} {rng.choice(given)},{score}")
    return ("\n".join(lines) + "\n").encode("utf-8")


def sales_csv() -> bytes:
    """About 500 rows with 15 duplicates and dates in two formats, as the Excel assignment describes."""
    rng = random.Random(11)
    regions = ["Huế", "Đà Nẵng", "Hà Nội", "TP. Hồ Chí Minh"]
    products = [("Bút gel", 12000), ("Sổ tay A5", 45000), ("Balo", 320000), ("Tai nghe", 180000)]
    rows = []
    for i in range(1, 486):
        month, day = rng.randint(1, 3), rng.randint(1, 28)
        date = f"2026-{month:02d}-{day:02d}" if i % 4 else f"{day:02d}/{month:02d}/2026"
        product, price = rng.choice(products)
        qty = rng.randint(1, 9)
        rows.append(f"DH{i:04d},{date},{rng.choice(regions)} ,{product},{qty},{price * qty}")
    rows += rng.sample(rows, 15)
    rng.shuffle(rows)
    return ("ma_don,ngay,khu_vuc,san_pham,so_luong,doanh_thu\n" + "\n".join(rows) + "\n").encode("utf-8")


def shop_sql() -> bytes:
    rng = random.Random(3)
    cities = ["Huế", "Đà Nẵng", "Hà Nội", "TP. Hồ Chí Minh"]
    products = [("Bút gel", 12000), ("Sổ tay A5", 45000), ("Balo", 320000), ("Tai nghe", 180000)]
    out = ["CREATE TABLE customers (id INT PRIMARY KEY, name VARCHAR(80), city VARCHAR(40));",
           "CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT, total DECIMAL(12,0), created_at DATE);",
           "CREATE TABLE order_items (order_id INT, product VARCHAR(60), quantity INT, price DECIMAL(12,0));"]
    for c in range(1, 21):
        out.append(f"INSERT INTO customers VALUES ({c}, 'Khách {c:02d}', '{rng.choice(cities)}');")
    order_id = 0
    for c in range(1, 18):  # customers 18 to 20 never buy, for the LEFT JOIN exercise
        for _ in range(rng.randint(1, 4)):
            order_id += 1
            total = 0
            items = []
            for product, price in rng.sample(products, rng.randint(1, 3)):
                qty = rng.randint(1, 5)
                total += qty * price
                items.append(f"INSERT INTO order_items VALUES ({order_id}, '{product}', {qty}, {price});")
            out.append(f"INSERT INTO orders VALUES ({order_id}, {c}, {total}, '2026-{rng.randint(1, 9):02d}-{rng.randint(1, 28):02d}');")
            out += items
    return ("\n".join(out) + "\n").encode("utf-8")


ATTACHMENTS = {"python": [("scores.csv", "text/csv", scores_csv)],
               "excel": [("du-lieu-ban-hang.csv", "text/csv", sales_csv)],
               "sql": [("cua-hang.sql", "text/plain", shop_sql)]}
