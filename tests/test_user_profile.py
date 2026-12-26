import pytest

from core import config

DEFAULTS = {"user_name": "User", "user_handle": "User", "user_location": "Unknown", "raw": {}}


def load(monkeypatch, tmp_path, content: bytes):
    folder = tmp_path / "memory" / "core"
    folder.mkdir(parents=True)
    (folder / "human.json").write_bytes(content)
    monkeypatch.setattr(config, "PROJECT_ROOT", tmp_path)
    return config.load_user()


@pytest.mark.parametrize("content", [b"[]", b"null", b'"Ada"', b"7", b"{broken", b"\xff\xfe\x00"])
def test_a_profile_that_is_not_an_object_falls_back(monkeypatch, tmp_path, content):
    assert load(monkeypatch, tmp_path, content) == DEFAULTS


def test_a_good_profile_is_used(monkeypatch, tmp_path):
    user = load(monkeypatch, tmp_path, b'{"name": "Ada", "user_location": "London"}')
    assert (user["user_name"], user["user_handle"], user["user_location"]) == ("Ada", "User", "London")
