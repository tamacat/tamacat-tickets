#!/usr/bin/env python3
"""Compares the REST API's writes of tamacat-tickets with Redmine 7.0.3 on the same database (T-401).

Each scenario runs on both sides with the same user: the side creates its own issues, time
entries and wiki pages, changes them and reads them back with the read API (already compared by
compare.py). The answers are compared after replacing the ids each side created, the times and
the side's tag in titles ("RestR" / "RestT"). For 422 only the status and the number of messages
are compared: the messages are tamacat-tickets' own.

    python3 docker/restcompat/compare_writes.py --tickets http://127.0.0.1:8080/tickets \\
        --redmine http://127.0.0.1:3000 --key admin=<key> --key carol=<key> --key dave=<key>

Writes go to the database: use a test database.
"""
import argparse
import json
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

TIME = re.compile(r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$")


class Side:
    def __init__(self, name, base, tag):
        self.name, self.base, self.tag = name, base.rstrip("/"), tag
        self.ids = {}  # created id -> label

    def call(self, key, method, path, body=None, ctype="application/json", raw=None):
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        req = urllib.request.Request(self.base + path, data=data, method=method)
        req.add_header("X-Redmine-API-Key", key)
        if data is not None:
            req.add_header("Content-Type", ctype)
        try:
            with urllib.request.urlopen(req) as res:
                status, text, location = res.status, res.read().decode(), res.headers.get("Location")
        except urllib.error.HTTPError as e:
            status, text, location = e.code, e.read().decode(), e.headers.get("Location")
        try:
            parsed = json.loads(text) if text.strip() else None
        except ValueError:
            parsed = text
        return status, parsed, location


# objects whose ids are masters, never created by a scenario
MASTERS = {"project", "tracker", "status", "priority", "author", "user", "assigned_to", "category", "fixed_version",
           "activity", "custom_fields", "allowed_statuses", "watchers"}


def normalize(side, v, key=None, parent=None):
    if key == "journals" and isinstance(v, list):
        return [normalize(side, dict(x, id="<journal>"), None, key) for x in v]
    if isinstance(v, dict):
        return {k: normalize(side, x, k, key) for k, x in v.items()}
    if isinstance(v, list):
        return [normalize(side, x, key, parent) for x in v]
    if isinstance(v, int) and not isinstance(v, bool) and v in side.ids and parent not in MASTERS \
            and (key is None or key == "id" or key.endswith("_id") or key == "parent"):
        return side.ids[v]
    if isinstance(v, str):
        if TIME.match(v):
            return "<time>"
        if key in ("old_value", "new_value", "value", "name") and v.isdigit() and int(v) in side.ids:
            return side.ids[int(v)]
        if key == "token":
            return re.sub(r"^\d+\.", "<id>.", v)
        v = v.replace(side.base, "<base>").replace(side.tag, "<tag>")
        path = urllib.parse.urlsplit(side.base).path
        if path and v.startswith(path + "/"):
            v = "<base>" + v[len(path):]
        elif v.startswith("/"):
            v = "<base>" + v
        v = re.sub(r"/(issues|relations|time_entries|attachments/download|attachments/thumbnail)/(\d+)",
                   lambda m: "/%s/%s" % (m.group(1), side.ids.get(int(m.group(2)), m.group(2))), v)
        return v
    return v


class Run:
    def __init__(self, args):
        self.r = Side("redmine", args.redmine, "RestR")
        self.t = Side("tickets", args.tickets, "RestT")
        self.keys = dict(k.split("=", 1) for k in args.key)
        self.show = args.show
        self.equal = self.total = 0

    def both(self, label, user, method, path, body=None, created=None, errors_only=False, **kw):
        """Runs on both sides (path and body may be functions of the side); returns (redmine, tickets) answers."""
        out = []
        for side in (self.r, self.t):
            p = path(side) if callable(path) else path
            b = body(side) if callable(body) else body
            status, parsed, location = side.call(self.keys[user], method, p, b, **kw)
            if created and status == 201 and isinstance(parsed, dict):
                obj = next(iter(parsed.values()))
                if isinstance(obj, dict) and "id" in obj:
                    side.ids[obj["id"]] = "<%s>" % created
            out.append((status, parsed, location))
        (rs, rb, rl), (ts, tb, tl) = out
        if errors_only and rs == 422 and ts == 422:
            same = len(rb.get("errors", [])) == len(tb.get("errors", []))
            nr, nt = len(rb.get("errors", [])), len(tb.get("errors", []))
        else:
            nr, nt = normalize(self.r, rb), normalize(self.t, tb)
            same = rs == ts and json.dumps(nr) == json.dumps(nt)
        if rl or tl:
            same = same and normalize(self.r, rl or "") == normalize(self.t, tl or "")
        self.total += 1
        self.equal += same
        print("%-5s %-6s %-48s %s %s %s" % (user, method, label, rs, ts, "ok" if same else "DIFF"))
        if not same and self.show:
            print("   redmine:", json.dumps(nr, ensure_ascii=False)[:20000], rl)
            print("   tickets:", json.dumps(nt, ensure_ascii=False)[:20000], tl)
        return out

    def created(self, answers):
        """The ids each side created: {side: id}."""
        ids = {}
        for side, (status, parsed, _) in zip((self.r, self.t), answers):
            obj = next(iter(parsed.values())) if isinstance(parsed, dict) and parsed else {}
            ids[side.name] = obj.get("id") if isinstance(obj, dict) else None
        return ids

    def scenarios(self):
        ISSUE_GET = "/issues/%s.json?include=children,attachments,relations,journals,watchers,allowed_statuses"
        # ---- issues ----
        a = self.both("create (minimal)", "carol", "POST", "/issues.json",
                      {"issue": {"project_id": "pub", "subject": "REST create"}}, created="i1")
        i1 = self.created(a)
        b = self.both("create in project path (fields)", "carol", "POST", "/projects/pub/issues.json",
                      {"issue": {"subject": "REST fields", "description": "line1\nline2", "priority_id": 2,
                                 "start_date": "2026-12-01", "due_date": "2026-12-20", "estimated_hours": 2.5,
                                 "done_ratio": 30, "watcher_user_ids": [9]}}, created="i2")
        i2 = self.created(b)
        cf = self.both("create with custom_fields", "carol", "POST", "/issues.json",
                       {"issue": {"project_id": 2, "subject": "REST cf", "custom_fields": [{"id": 1, "value": "ACME"}]}},
                       created="i3")
        i3 = self.created(cf)
        self.both("update custom_fields", "carol", "PUT", lambda s: "/issues/%s.json" % i3[s.name],
                  {"issue": {"custom_fields": [{"id": 1, "value": "Other"}]}})
        self.both("show custom_fields", "carol", "GET", lambda s: ISSUE_GET % i3[s.name])
        self.both("delete issue with custom_fields", "carol", "DELETE", lambda s: "/issues/%s.json" % i3[s.name])
        self.both("create without subject", "carol", "POST", "/issues.json",
                  {"issue": {"project_id": "pub"}}, errors_only=True)
        self.both("create with bad dates", "carol", "POST", "/issues.json",
                  {"issue": {"project_id": "pub", "subject": "x", "start_date": "2026-12-20", "due_date": "2026-12-01"}},
                  errors_only=True)
        self.both("create in unknown project", "carol", "POST", "/projects/nosuch/issues.json", {"issue": {"subject": "x"}})
        self.both("create in project of no membership", "carol", "POST", "/projects/priv/issues.json", {"issue": {"subject": "x"}})
        self.both("create with project_id of no membership", "carol", "POST", "/issues.json",
                  {"issue": {"project_id": "priv", "subject": "x"}}, errors_only=True)
        self.both("create without body", "carol", "POST", "/issues.json", errors_only=True)
        self.both("create with invalid JSON", "carol", "POST", "/issues.json", raw=b"{", errors_only=True)
        self.both("show created", "carol", "GET", lambda s: ISSUE_GET % i2[s.name])

        self.both("update subject, notes", "carol", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  {"issue": {"subject": "REST updated", "notes": "a note", "priority_id": 3}})
        # PATCH is not compared: tamacat-httpd 1.7 answers 501 to it (its HTTP parser does not know the method)
        self.both("update done_ratio", "carol", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  {"issue": {"done_ratio": 50}})
        self.both("update private notes", "carol", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  {"issue": {"notes": "private", "private_notes": True}})
        self.both("update blank subject", "carol", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  {"issue": {"subject": ""}}, errors_only=True)
        self.both("update stale lock_version", "carol", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  {"issue": {"subject": "stale", "lock_version": 0}}, errors_only=True)
        self.both("update unknown issue", "carol", "PUT", "/issues/999999.json", {"issue": {"subject": "x"}})
        self.both("show updated", "carol", "GET", lambda s: ISSUE_GET % i1[s.name])
        self.both("update by another member (dave)", "dave", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  {"issue": {"notes": "from dave"}})
        self.both("show after dave", "admin", "GET", lambda s: ISSUE_GET % i1[s.name])

        # ---- watchers ----
        self.both("add watcher", "carol", "POST", lambda s: "/issues/%s/watchers.json" % i1[s.name], {"user_id": 9})
        self.both("add watcher (watcher[user_ids])", "admin", "POST", lambda s: "/issues/%s/watchers.json" % i1[s.name],
                  {"watcher": {"user_ids": [8, 9]}})
        self.both("show watchers", "admin", "GET", lambda s: "/issues/%s.json?include=watchers" % i1[s.name])
        self.both("remove watcher", "admin", "DELETE", lambda s: "/issues/%s/watchers/9.json" % i1[s.name])
        self.both("remove unknown watcher", "admin", "DELETE", lambda s: "/issues/%s/watchers/99999.json" % i1[s.name])
        self.both("show watchers after", "admin", "GET", lambda s: "/issues/%s.json?include=watchers" % i1[s.name])

        # ---- relations ----
        rel = self.both("create relation", "carol", "POST", lambda s: "/issues/%s/relations.json" % i1[s.name],
                        lambda s: {"relation": {"issue_to_id": i2[s.name], "relation_type": "precedes", "delay": 1}},
                        created="rel1")
        r1 = self.created(rel)
        self.both("create relation to itself", "carol", "POST", lambda s: "/issues/%s/relations.json" % i1[s.name],
                  lambda s: {"relation": {"issue_to_id": i1[s.name], "relation_type": "relates"}}, errors_only=True)
        self.both("create relation without issue", "carol", "POST", lambda s: "/issues/%s/relations.json" % i1[s.name],
                  {"relation": {"relation_type": "relates"}}, errors_only=True)
        self.both("relations of issue", "carol", "GET", lambda s: "/issues/%s/relations.json" % i1[s.name])
        self.both("relation", "carol", "GET", lambda s: "/relations/%s.json" % r1[s.name])
        self.both("unknown relation", "carol", "GET", "/relations/999999.json")
        self.both("show after relation", "carol", "GET", lambda s: ISSUE_GET % i2[s.name])
        self.both("delete relation", "carol", "DELETE", lambda s: "/relations/%s.json" % r1[s.name])
        self.both("relations after delete", "carol", "GET", lambda s: "/issues/%s/relations.json" % i1[s.name])

        # ---- uploads ----
        up = self.both("upload", "carol", "POST", "/uploads.json?filename=rest.txt", raw=b"hello REST\n",
                       ctype="application/octet-stream", created="up1")
        tokens = {side.name: (ans[1] or {}).get("upload", {}).get("token") for side, ans in zip((self.r, self.t), up)}
        self.both("upload with JSON content type", "carol", "POST", "/uploads.json?filename=x.txt", raw=b"x")
        self.both("attach upload to issue", "carol", "PUT", lambda s: "/issues/%s.json" % i1[s.name],
                  lambda s: {"issue": {"notes": "file", "uploads": [{"token": tokens[s.name], "filename": "rest.txt",
                                                                     "description": "a file", "content_type": "text/plain"}]}})
        shown = self.both("show attachments", "carol", "GET", lambda s: ISSUE_GET % i1[s.name])
        att = {}
        for side, ans in zip((self.r, self.t), shown):
            for x in ((ans[1] or {}).get("issue", {}).get("attachments", [])):
                att[side.name] = x["id"]
                side.ids[x["id"]] = "<att1>"
        self.both("attachment", "carol", "GET", lambda s: "/attachments/%s.json" % att.get(s.name))
        self.both("delete attachment (dave)", "dave", "DELETE", lambda s: "/attachments/%s.json" % att.get(s.name))
        self.both("delete attachment", "carol", "DELETE", lambda s: "/attachments/%s.json" % att.get(s.name))
        self.both("show after attachment delete", "carol", "GET", lambda s: ISSUE_GET % i1[s.name])

        # ---- time entries ----
        te = self.both("log time on issue", "carol", "POST", "/time_entries.json",
                       lambda s: {"time_entry": {"issue_id": i1[s.name], "activity_id": 8, "hours": 1.5, "spent_on": "2026-12-01",
                                                 "comments": "REST"}}, created="te1")
        t1 = self.created(te)
        self.both("log time (issue path)", "carol", "POST", lambda s: "/issues/%s/time_entries.json" % i1[s.name],
                  {"time_entry": {"hours": "0:30", "spent_on": "2026-12-02", "activity_id": 9}}, created="te2")
        self.both("log time (project path)", "carol", "POST", "/projects/pub/time_entries.json",
                  {"time_entry": {"hours": 2, "spent_on": "2026-12-03", "activity_id": 8}}, created="te3")
        self.both("log time without hours", "carol", "POST", "/time_entries.json",
                  {"time_entry": {"project_id": 2, "spent_on": "2026-12-03", "activity_id": 8}}, errors_only=True)
        self.both("log time in other project", "carol", "POST", "/projects/priv/time_entries.json",
                  {"time_entry": {"hours": 1}})
        self.both("update time entry", "carol", "PUT", lambda s: "/time_entries/%s.json" % t1[s.name],
                  {"time_entry": {"hours": 3, "comments": "changed"}})
        self.both("update time entry invalid", "carol", "PUT", lambda s: "/time_entries/%s.json" % t1[s.name],
                  {"time_entry": {"hours": -1}}, errors_only=True)
        self.both("show time entry", "carol", "GET", lambda s: "/time_entries/%s.json" % t1[s.name])
        self.both("update time entry (dave)", "dave", "PUT", lambda s: "/time_entries/%s.json" % t1[s.name],
                  {"time_entry": {"hours": 4}})
        self.both("delete time entry", "carol", "DELETE", lambda s: "/time_entries/%s.json" % t1[s.name])
        self.both("show deleted time entry", "carol", "GET", lambda s: "/time_entries/%s.json" % t1[s.name])
        self.both("show issue with spent time", "carol", "GET", lambda s: "/issues/%s.json" % i1[s.name])

        # ---- wiki ----
        page = lambda s, suffix="": "/projects/pub/wiki/%sPage%s.json" % (s.tag, suffix)
        self.both("wiki create", "carol", "PUT", page, {"wiki_page": {"text": "h1. REST\n\nbody", "comments": "first"}})
        self.both("wiki update", "carol", "PUT", page, {"wiki_page": {"text": "h1. REST\n\nchanged", "comments": "second",
                                                                     "version": 1}})
        self.both("wiki update stale", "carol", "PUT", page, {"wiki_page": {"text": "stale", "version": 1}})
        self.both("wiki child", "carol", "PUT", lambda s: page(s, "Child"),
                  lambda s: {"wiki_page": {"text": "child", "parent_title": s.tag + "Page"}})
        self.both("wiki child with unknown parent", "carol", "PUT", lambda s: page(s, "Orphan"),
                  {"wiki_page": {"text": "x", "parent_title": "NoSuchPage"}}, errors_only=True)
        # not compared: Redmine 7.0.3 saves a new page without text as a page without content (204);
        # tamacat-tickets answers 422 "Text cannot be blank"
        wup = self.both("upload for wiki", "carol", "POST", "/uploads.json?filename=wiki.txt", raw=b"wiki file\n",
                        ctype="application/octet-stream", created="up2")
        wtokens = {side.name: (ans[1] or {}).get("upload", {}).get("token") for side, ans in zip((self.r, self.t), wup)}
        self.both("wiki update with upload", "carol", "PUT", page,
                  lambda s: {"wiki_page": {"text": "h1. REST\n\nchanged", "uploads": [{"token": wtokens[s.name],
                                                                                     "filename": "wiki.txt"}]}})
        self.both("wiki show", "carol", "GET", lambda s: page(s) + "?include=attachments")
        self.both("wiki show child", "carol", "GET", lambda s: page(s, "Child"))
        self.both("wiki in project without permission", "carol", "PUT", "/projects/priv/wiki/RestX.json",
                  {"wiki_page": {"text": "x"}})
        self.both("wiki delete", "carol", "DELETE", page)
        self.both("wiki child after delete", "carol", "GET", lambda s: page(s, "Child"))
        self.both("wiki delete child", "carol", "DELETE", lambda s: page(s, "Child"))
        self.both("wiki delete missing", "carol", "DELETE", lambda s: page(s, "Missing"))

        # ---- delete issues ----
        self.both("delete issue (dave)", "dave", "DELETE", lambda s: "/issues/%s.json" % i2[s.name])
        self.both("delete issue", "carol", "DELETE", lambda s: "/issues/%s.json" % i2[s.name])
        self.both("delete issue with time", "admin", "DELETE", lambda s: "/issues/%s.json" % i1[s.name])
        self.both("show deleted issue", "carol", "GET", lambda s: "/issues/%s.json" % i1[s.name])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tickets", default="http://127.0.0.1:8080/tickets")
    ap.add_argument("--redmine", default="http://127.0.0.1:3000")
    ap.add_argument("--key", action="append", required=True, help="name=api key (admin, carol and dave are used)")
    ap.add_argument("--show", action="store_true", help="print both answers when they differ")
    run = Run(ap.parse_args())
    run.scenarios()
    print("%d/%d equal" % (run.equal, run.total))
    sys.exit(0 if run.equal == run.total else 1)


if __name__ == "__main__":
    main()
