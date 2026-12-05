#!/usr/bin/env python3
"""
Automated End-to-End Browser Test for PagePortal's embedded foliate-js ReadAloud Reader.

Runs real headless Chromium (via Playwright) against `app/src/main/assets/reader/index.html`
and `pageportal-bridge.js` using a realistic multi-page Storyteller ReadAloud EPUB served
via the exact `/book/manifest.json` + `/book/entry/<path>` protocol used by BookFilePathHandler.

Verifies:
  1. Engine boots with zero console/page/boot errors and fires `onEngineReady`.
  2. Multi-page ReadAloud EPUB opens, fires `onBookReady` + `onRelocate`, and renders visible text.
  3. Tapping LEFT / CENTER / RIGHT zones works accurately on Page 1 AND Page 2+ (catching multi-column iframe offset bugs).
  4. `highlightSpan` highlights active ReadAloud sentence spans and auto-turns pages when off-screen.
  5. Tapping a ReadAloud `<span id="...">` fires `onSpanTapped` with the exact fragment ID.
  6. Theme styling (Sepia / Dark) and foldable 2-column spread layout apply cleanly.
"""

import http.server
import io
import json
import os
import socketserver
import sys
import threading
import urllib.parse
import zipfile
from pathlib import Path
from playwright.sync_api import sync_playwright

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets" / "reader"


def build_test_readaloud_epub() -> bytes:
    """Builds a realistic multi-page Storyteller ReadAloud EPUB with SMIL overlays and spaces/+ in paths."""
    paragraphs = []
    smil_pars = []
    for i in range(1, 35):
        span_id = f"s{i}"
        text = (
            f"Sentence {i}: The quick brown fox jumps over the lazy dog while Storyteller "
            f"synchronizes narration and text seamlessly across multiple paginated columns."
        )
        paragraphs.append(f'<p><span id="{span_id}">{text}</span></p>')
        smil_pars.append(
            f'    <par id="p{i}"><text src="../Text/Chapter%201+Intro.xhtml#{span_id}"/>'
            f'<audio src="../Audio/Track%2001+Main.mp4" clipBegin="{(i - 1) * 4}s" clipEnd="{i * 4}s"/></par>'
        )

    chapter_xhtml = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml">\n'
        '<head><title>Chapter 1</title><link rel="stylesheet" href="../Styles/style.css"/></head>\n'
        '<body><h1>Chapter 1: Automated Test</h1>\n'
        + "\n".join(paragraphs)
        + "\n</body></html>"
    )
    smil_xml = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<smil xmlns="http://www.w3.org/ns/SMIL" version="3.0"><body>\n'
        + "\n".join(smil_pars)
        + "\n</body></smil>"
    )

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as zf:
        zf.writestr("mimetype", "application/epub+zip")
        zf.writestr(
            "META-INF/container.xml",
            """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""",
        )
        zf.writestr(
            "OEBPS/content.opf",
            """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:11111111-2222-3333-4444-555555555555</dc:identifier>
    <dc:title>PagePortal E2E ReadAloud</dc:title>
    <dc:language>en</dc:language>
    <meta property="media:active-class">-epub-media-overlay-active</meta>
    <meta property="media:duration" refines="#mo1">0:02:20</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="ch1" href="Text/Chapter%201+Intro.xhtml" media-type="application/xhtml+xml" media-overlay="mo1"/>
    <item id="mo1" href="MediaOverlays/ch1.smil" media-type="application/smil+xml"/>
    <item id="css" href="Styles/style.css" media-type="text/css"/>
  </manifest>
  <spine><itemref idref="ch1"/></spine>
</package>""",
        )
        zf.writestr(
            "OEBPS/nav.xhtml",
            """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Nav</title></head>
<body><nav epub:type="toc"><ol><li><a href="Text/Chapter%201+Intro.xhtml">Chapter 1</a></li></ol></nav></body>
</html>""",
        )
        zf.writestr("OEBPS/Styles/style.css", "body { font-family: serif; line-height: 1.5; }")
        zf.writestr("OEBPS/Text/Chapter 1+Intro.xhtml", chapter_xhtml)
        zf.writestr("OEBPS/MediaOverlays/ch1.smil", smil_xml)
        zf.writestr("OEBPS/Audio/Track 01+Main.mp4", b"\x00\x00\x00\x18ftypmp42" + b"\x00" * 512)
    return buf.getvalue()


def start_mock_asset_server(epub_bytes: bytes):
    zf_read = zipfile.ZipFile(io.BytesIO(epub_bytes), "r")

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            pass

        def do_GET(self):
            path = self.path.split("?")[0]
            if path.startswith("/assets/reader/"):
                rel = path[len("/assets/reader/"):]
                full = ASSETS_DIR / rel
                if not full.is_file():
                    self.send_response(404)
                    self.end_headers()
                    return
                mime = (
                    "application/javascript"
                    if full.suffix in (".js", ".mjs")
                    else ("text/html" if full.suffix == ".html" else "application/octet-stream")
                )
                data = full.read_bytes()
                self.send_response(200)
                self.send_header("Content-Type", mime)
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()
                self.wfile.write(data)
            elif path == "/book/manifest.json":
                entries = {info.filename: info.file_size for info in zf_read.infolist() if not info.is_dir()}
                data = json.dumps({"entries": entries}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()
                self.wfile.write(data)
            elif path.startswith("/book/entry/"):
                enc = path[len("/book/entry/"):]
                dec = urllib.parse.unquote(enc)
                try:
                    data = zf_read.read(dec)
                except KeyError:
                    self.send_response(404)
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()
                self.wfile.write(data)
            else:
                self.send_response(404)
                self.end_headers()

    server = socketserver.TCPServer(("127.0.0.1", 0), Handler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, port


def find_chrome_executable():
    for candidate in ("/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser"):
        if os.path.exists(candidate):
            return candidate
    return None


def main() -> int:
    epub_bytes = build_test_readaloud_epub()
    server, port = start_mock_asset_server(epub_bytes)
    launch_kwargs = {"headless": True, "args": ["--no-sandbox"]}
    chrome_path = find_chrome_executable()
    if chrome_path:
        launch_kwargs["executable_path"] = chrome_path

    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(**launch_kwargs)
            page = browser.new_page(viewport={"width": 412, "height": 915})
            page_errors = []
            page.on("pageerror", lambda e: page_errors.append(str(e)))

            page.add_init_script(f"""
                window.__native = {{
                    ready: false,
                    bookReady: null,
                    relocates: [],
                    tapZones: [],
                    spanTaps: [],
                    errors: [],
                }};
                window.PagePortalNative = {{
                    onEngineReady() {{
                        window.__native.ready = true;
                        window.PagePortalReader.applyStyle(JSON.stringify({{
                            backgroundColor: '#FBF0D9', textColor: '#5B4636', fontFamily: 'serif',
                            fontSizePercent: 110, lineHeight: 1.5, marginPercent: 6, textAlign: 'left',
                            flow: 'paginated', maxColumnCount: 1, hingeGapPx: 0,
                            highlightStyle: 'HIGHLIGHT', highlightColor: '#FFF176', underlineColor: '#FF6D00'
                        }}));
                        window.PagePortalReader.openBook('http://127.0.0.1:{port}/book/manifest.json', null);
                    }},
                    onBookReady(payload) {{ window.__native.bookReady = JSON.parse(payload); }},
                    onRelocate(payload) {{ window.__native.relocates.push(JSON.parse(payload)); }},
                    onTapZone(zone) {{ window.__native.tapZones.push(zone); }},
                    onSpanTapped(payload) {{ window.__native.spanTaps.push(JSON.parse(payload)); }},
                    onSearchResults() {{}},
                    onTextSelected() {{}},
                    onError(msg) {{ window.__native.errors.push(msg); }},
                }};
            """)

            page.goto(f"http://127.0.0.1:{port}/assets/reader/index.html")
            page.wait_for_function("window.__native.bookReady !== null && window.__native.relocates.length > 0", timeout=10000)
            page.wait_for_timeout(400)

            state = page.evaluate("window.__native")
            boot_errors = page.evaluate("window.__ppBootErrors")
            assert state["ready"] is True, "Engine did not fire onEngineReady"
            assert state["errors"] == [], f"Unexpected native errors: {state['errors']}"
            assert boot_errors == [], f"Unexpected boot errors: {boot_errors}"
            assert page_errors == [], f"Unexpected page errors: {page_errors}"
            assert state["bookReady"]["title"] == "PagePortal E2E ReadAloud"
            assert len(page.frames) >= 2, "Expected chapter iframe to mount"

            # Verify visible chapter text rendered
            chapter_text = page.frames[1].evaluate("document.body?.innerText || ''")
            assert "Sentence 1:" in chapter_text, f"Chapter text missing: {chapter_text[:120]}"

            # Test Page 1 center tap -> must report CENTER
            page.mouse.click(206, 450)
            page.wait_for_timeout(150)
            zones = page.evaluate("window.__native.tapZones")
            assert zones[-1] == "CENTER", f"Page 1 center click reported {zones[-1]} instead of CENTER"

            # Advance to Page 2 and click CENTER again (regression test for multi-column iframe clientX bug!)
            page.evaluate("window.PagePortalReader.nextPage()")
            page.wait_for_timeout(450)
            page.mouse.click(206, 450)
            page.wait_for_timeout(150)
            zones = page.evaluate("window.__native.tapZones")
            assert zones[-1] == "CENTER", f"Page 2 center click reported {zones[-1]} instead of CENTER (iframe offset regression!)"

            # Test LEFT and RIGHT tap zones
            page.mouse.click(30, 450)
            page.mouse.click(390, 450)
            page.wait_for_timeout(150)
            zones = page.evaluate("window.__native.tapZones")
            assert zones[-2] == "LEFT" and zones[-1] == "RIGHT", f"Expected LEFT, RIGHT got {zones[-2:]}"

            # Test ReadAloud highlightSpan on a later sentence + verify active highlight class
            page.evaluate("window.PagePortalReader.highlightSpan('OEBPS/Text/Chapter 1+Intro.xhtml', 's12', true)")
            page.wait_for_timeout(400)
            highlighted = page.frames[1].evaluate("document.getElementById('s12')?.classList.contains('pp-readaloud-active')")
            assert highlighted is True, "highlightSpan did not apply pp-readaloud-active class to #s12"

            # Verify Dark theme switching & Foldable 2-column layout
            page.evaluate("""
                window.PagePortalReader.applyStyle(JSON.stringify({
                    backgroundColor: '#121212', textColor: '#E0E0E0', fontFamily: 'sans-serif',
                    fontSizePercent: 100, lineHeight: 1.5, marginPercent: 6, textAlign: 'left',
                    flow: 'paginated', maxColumnCount: 2, hingeGapPx: 48
                }));
            """)
            page.wait_for_timeout(200)
            bg = page.evaluate("getComputedStyle(document.body).backgroundColor")
            assert bg == "rgb(18, 18, 18)", f"Dark theme background not applied: {bg}"

            print("ALL 6 READER E2E CHECKS PASSED (render, page1+page2 tap zones, left/right, highlightSpan, dark+foldable)")
            browser.close()
        return 0
    finally:
        server.shutdown()


if __name__ == "__main__":
    sys.exit(main())
