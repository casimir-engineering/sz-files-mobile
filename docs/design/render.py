"""Render the design mockups to PNG: python3 docs/design/render.py  (needs: pip install playwright; playwright install chromium)."""
import pathlib
from playwright.sync_api import sync_playwright

HERE = pathlib.Path(__file__).resolve().parent

with sync_playwright() as p:
    browser = p.chromium.launch()
    for html in sorted(HERE.glob("*.html")):
        page = browser.new_page(viewport={"width": 2400, "height": 1200}, device_scale_factor=2)
        page.goto(html.as_uri())
        page.wait_for_load_state("networkidle")
        page.evaluate("document.fonts.ready")
        page.wait_for_timeout(300)
        box = page.evaluate("""() => { const b = document.body.getBoundingClientRect();
            let w = 0, h = 0; for (const c of document.body.children) { const r = c.getBoundingClientRect();
            w = Math.max(w, r.right); h = Math.max(h, r.bottom); } return {w: Math.ceil(w) + 24, h: Math.ceil(h) + 24}; }""")
        page.screenshot(path=str(html.with_suffix(".png")), clip={"x": 0, "y": 0, "width": box["w"], "height": box["h"]})
        print("rendered", html.with_suffix(".png").name, box)
    browser.close()
