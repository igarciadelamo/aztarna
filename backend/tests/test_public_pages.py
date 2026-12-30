"""Public branding pages used by Google OAuth publishing."""

import pytest
from fastapi.testclient import TestClient

from aztarna.main import app

client = TestClient(app)


@pytest.mark.parametrize("path", ["/about", "/about/", "/about/privacy", "/about/terms"])
def test_branding_pages_are_public(path):
    response = client.get(path)
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/html")
    assert response.headers["cache-control"] == "public, max-age=3600"
    assert "default-src 'none'" in response.headers["content-security-policy"]
    assert response.headers["x-content-type-options"] == "nosniff"
    assert response.headers["x-frame-options"] == "DENY"
    assert response.headers["referrer-policy"] == "no-referrer"
    assert "http://" not in response.text and "https://" not in response.text


def test_root_is_still_404():
    assert client.get("/").status_code == 404


def test_branding_home_links_to_console_privacy_and_terms():
    html = client.get("/about/").text
    assert 'href="/ops"' in html
    assert 'href="/about/privacy"' in html
    assert 'href="/about/terms"' in html
    assert "sky forecast" in html.lower()


def test_branding_home_does_not_link_to_itself():
    html = client.get("/about/").text
    assert 'href="/about"' not in html
    assert 'href="/about/"' not in html


def test_privacy_policy_discloses_google_data_use():
    html = client.get("/about/privacy").text
    for needle in (
        "id_token",
        "access tokens",
        "refresh tokens",
        "allowlist",
        "12 hours",
        "advertising",
        "sell or share",
    ):
        assert needle in html


def test_terms_page_mentions_console_and_third_parties():
    html = client.get("/about/terms").text
    assert "/ops" in html
    assert "as-is" in html
    assert "Google" in html


def test_branding_pages_do_not_enter_openapi():
    paths = client.get("/openapi.json").json()["paths"]
    assert all(not path.startswith("/about") for path in paths)
    assert "/" not in paths
