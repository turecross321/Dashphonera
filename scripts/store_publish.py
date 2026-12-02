#!/usr/bin/env python3
"""Upload the Play store listing (texts + graphics from store/) and, optionally, promote a build to production.

Usage:
    python scripts/store_publish.py [--listing] [--promote VERSION_CODE] [--draft]

  --listing          title, short + full description from store/listing.md; icon, feature graphic and
                     phone screenshots (store/screenshots/*.png, in name order) — replaces the ones in Play
  --promote CODE     release that versionCode (already uploaded, e.g. to internal) to the production track,
                     with store/release_notes.txt as the notes
  --draft            make the production release a draft instead of sending it for review

Same service-account key as scripts/release.py. Everything goes into one edit, committed at the end.
"""
import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STORE = ROOT / "store"
sys.path.insert(0, str(Path(__file__).resolve().parent))
from release import package_name, service_account_file  # noqa: E402


def blocks(md):
    """The ``` blocks of listing.md that follow the title / short / full headings."""
    out = {}
    for key, heading in (("title", "## App title"), ("short", "## Short description"), ("full", "## Full description")):
        i = md.index(heading)
        a = md.index("```", i) + 3
        b = md.index("```", a)
        out[key] = md[a:b].strip("\n")
    return out


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--listing", action="store_true")
    p.add_argument("--promote", type=int)
    p.add_argument("--draft", action="store_true")
    args = p.parse_args()
    if not args.listing and args.promote is None:
        p.error("nothing to do")

    from google.oauth2 import service_account
    from googleapiclient.discovery import build as api
    from googleapiclient.http import MediaFileUpload

    creds = service_account.Credentials.from_service_account_file(
        str(service_account_file()), scopes=["https://www.googleapis.com/auth/androidpublisher"])
    edits = api("androidpublisher", "v3", credentials=creds, cache_discovery=False).edits()
    pkg = package_name()
    eid = edits.insert(packageName=pkg, body={}).execute()["id"]
    lang = edits.details().get(packageName=pkg, editId=eid).execute().get("defaultLanguage", "en-US")

    try:
        if args.listing:
            t = blocks((STORE / "listing.md").read_text(encoding="utf-8"))
            assert len(t["title"]) <= 30 and len(t["short"]) <= 80 and len(t["full"]) <= 4000, "listing text too long"
            edits.listings().update(packageName=pkg, editId=eid, language=lang, body={
                "language": lang, "title": t["title"], "shortDescription": t["short"], "fullDescription": t["full"],
            }).execute()
            print(f"Listing text ({lang}) updated")

            def images(kind, files):
                edits.images().deleteall(packageName=pkg, editId=eid, language=lang, imageType=kind).execute()
                for f in files:
                    edits.images().upload(packageName=pkg, editId=eid, language=lang, imageType=kind,
                                          media_body=MediaFileUpload(str(f), mimetype="image/png")).execute()
                print(f"{kind}: {len(files)} uploaded")

            images("icon", [STORE / "play_icon_512.png"])
            images("featureGraphic", [STORE / "feature_graphic.png"])
            shots = sorted((STORE / "screenshots").glob("*.png"))
            if shots:
                images("phoneScreenshots", shots)

        if args.promote is not None:
            notes = (STORE / "release_notes.txt").read_text(encoding="utf-8").strip()
            assert len(notes) <= 500, "release notes over 500 characters"
            release = {
                "versionCodes": [str(args.promote)],
                "status": "draft" if args.draft else "completed",
                "releaseNotes": [{"language": lang, "text": notes}],
            }
            edits.tracks().update(packageName=pkg, editId=eid, track="production",
                                  body={"track": "production", "releases": [release]}).execute()
            print(f"Production release of versionCode {args.promote}" + (" (draft)" if args.draft else ""))

        edits.commit(packageName=pkg, editId=eid).execute()
        print("Committed")
    except Exception:
        edits.delete(packageName=pkg, editId=eid).execute()
        raise


if __name__ == "__main__":
    main()
