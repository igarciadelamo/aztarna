"""Public landing, privacy and terms pages for OAuth brand verification."""

from pathlib import Path

from fastapi import APIRouter
from fastapi.responses import HTMLResponse

PUBLIC_DIR = Path(__file__).parent / "public"
PUBLIC_PAGE_HEADERS = {
    "Cache-Control": "public, max-age=3600",
    "Content-Security-Policy": (
        "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'"
    ),
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
}

router = APIRouter(include_in_schema=False)


def _page(name: str) -> HTMLResponse:
    html = (PUBLIC_DIR / name).read_text(encoding="utf-8")
    return HTMLResponse(html, headers=PUBLIC_PAGE_HEADERS)


@router.get("/about")
@router.get("/about/")
def about() -> HTMLResponse:
    return _page("index.html")


@router.get("/about/privacy")
def privacy() -> HTMLResponse:
    return _page("privacy.html")


@router.get("/about/terms")
def terms() -> HTMLResponse:
    return _page("terms.html")
