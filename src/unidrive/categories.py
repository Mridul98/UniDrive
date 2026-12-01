"""Bucket files into human-friendly types for the storage breakdown."""

from __future__ import annotations

import mimetypes

CATEGORIES = ("Images", "Videos", "Audio", "Documents", "Spreadsheets",
              "Presentations", "Archives", "Code", "Other")

_EXT = {
    "Documents": {"pdf", "doc", "docx", "odt", "rtf", "txt", "md", "pages", "epub"},
    "Spreadsheets": {"xls", "xlsx", "ods", "csv", "tsv", "numbers"},
    "Presentations": {"ppt", "pptx", "odp", "key"},
    "Archives": {"zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "dmg", "iso"},
    "Code": {"py", "js", "ts", "java", "c", "cpp", "h", "cs", "go", "rs", "rb", "php",
             "html", "css", "json", "yaml", "yml", "xml", "sql", "sh", "ipynb"},
    "Images": {"heic", "heif", "raw", "cr2", "nef", "psd", "webp", "svg"},
    "Videos": {"mkv", "mov", "m4v"},
    "Audio": {"flac", "m4a", "aac", "opus"},
}


def mime_for(name: str) -> str:
    mime, _ = mimetypes.guess_type(name, strict=False)
    return mime or "application/octet-stream"


def category_for(name: str) -> str:
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    for cat, exts in _EXT.items():
        if ext in exts:
            return cat
    major = mime_for(name).split("/", 1)[0]
    return {"image": "Images", "video": "Videos", "audio": "Audio",
            "text": "Documents"}.get(major, "Other")
