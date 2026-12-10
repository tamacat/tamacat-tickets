#!/usr/bin/env python3
"""Compares the REST API answers of tamacat-tickets and Redmine 7.0.3 on the same database.

Both applications must use the same database (docs/OPERATIONS.md 5). Each URL is asked of
both, as each user, and the status codes and JSON bodies (key order included) must be equal.
Only the host part of content_url / thumbnail_url is replaced, since the two run on
different ports.

  python3 docker/restcompat/compare.py --tickets http://127.0.0.1:8090/tickets \
      --redmine http://127.0.0.1:13001 --key admin=<API key> --key carol=<API key>

Options:
  --url PATH     compare only these paths (repeatable); default: the built-in list
  --show         print both answers of the paths that differ
Exit status 1 when anything differs.
"""
import argparse
import json
import sys
import urllib.error
import urllib.parse
import urllib.request

PATHS = [
    # masters
    "/issue_statuses.json", "/trackers.json", "/enumerations/issue_priorities.json",
    "/enumerations/time_entry_activities.json", "/enumerations/document_categories.json",
    "/enumerations/unknown.json", "/custom_fields.json", "/roles.json", "/roles/3.json", "/roles/1.json", "/roles/999.json",
    # users
    "/users/current.json", "/users/current.json?include=memberships,groups", "/users/1.json", "/users/5.json",
    "/users/8.json?include=memberships", "/users/9999.json",
    # projects
    "/projects.json", "/projects.json?limit=2&offset=1", "/projects.json?status=5", "/projects.json?status=1|5",
    "/projects.json?nometa=1", "/projects.json?include=trackers,issue_categories,enabled_modules,time_entry_activities,issue_custom_fields",
    "/projects/demo.json", "/projects/1.json?include=trackers,issue_categories,enabled_modules,time_entry_activities,issue_custom_fields",
    "/projects/priv.json", "/projects/child.json", "/projects/closed.json", "/projects/archived.json", "/projects/nothing.json",
    "/projects/override.json?include=time_entry_activities",
    # issues
    "/issues.json", "/issues.json?limit=5", "/issues.json?offset=3&limit=4", "/issues.json?page=2&limit=10",
    "/issues.json?status_id=*", "/issues.json?status_id=closed&sort=updated_on:desc", "/issues.json?status_id=c",
    "/issues.json?project_id=1", "/issues.json?project_id=demo&status_id=*", "/projects/demo/issues.json",
    "/projects/priv/issues.json?status_id=*", "/projects/nothing/issues.json", "/issues.json?assigned_to_id=me",
    "/issues.json?tracker_id=1&status_id=*&sort=id", "/issues.json?include=attachments,relations&status_id=*&limit=100",
    "/issues.json?f[]=status_id&op[status_id]=*&f[]=subject&op[subject]=~&v[subject][]=チケット",
    "/issues.json?status_id=*&limit=100&offset=20", "/issues.json?nometa=1&limit=2",
    "/issues/1.json", "/issues/1.json?include=children,attachments,relations,journals,watchers,changesets,allowed_statuses",
    "/issues/2.json?include=children,relations,journals", "/issues/59.json?include=attachments,journals",
    "/issues/62.json?include=attachments,journals,relations,watchers", "/issues/9999.json", "/issues/abc.json",
    # memberships, versions, categories
    "/projects/demo/memberships.json", "/projects/9/memberships.json", "/projects/8/memberships.json?limit=1&offset=1",
    "/memberships/1.json", "/memberships/9999.json",
    "/projects/demo/versions.json", "/projects/pub/versions.json", "/projects/child.json", "/versions/1.json", "/versions/2.json",
    "/versions/9999.json",
    "/projects/demo/issue_categories.json", "/issue_categories/1.json", "/issue_categories/9999.json",
    # time entries
    "/time_entries.json", "/time_entries.json?limit=1", "/projects/demo/time_entries.json", "/time_entries.json?project_id=1",
    "/time_entries.json?user_id=me", "/time_entries.json?from=2020-01-01&to=2030-12-31", "/time_entries/1.json",
    "/time_entries/2.json", "/time_entries/9999.json",
    # wiki
    "/projects/demo/wiki/index.json", "/projects/demo/wiki/Wiki.json", "/projects/demo/wiki/Wiki.json?include=attachments",
    "/projects/demo/wiki/Wiki/1.json", "/projects/demo/wiki/Nothing.json", "/projects/priv/wiki/index.json",
    "/projects/pub/wiki/index.json",
    # attachments
    "/attachments/1.json", "/attachments/2.json", "/attachments/5.json", "/attachments/9999.json",
]


def get(base, path, key, headers=None, full=False):
    path = urllib.parse.quote(path, safe="/?&=:,*!~%")
    h = dict(headers or {})
    if key:
        h["X-Redmine-API-Key"] = key
    req = urllib.request.Request(base + path, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as res:
            out = res.status, res.read().decode("utf-8"), res.headers
    except urllib.error.HTTPError as e:
        out = e.code, e.read().decode("utf-8", "replace"), e.headers
    return out if full else out[:2]


def basic(login, password):
    import base64
    return {"Authorization": "Basic " + base64.b64encode(f"{login}:{password}".encode()).decode()}


def auth_checks(a, keys):
    """Status codes and WWW-Authenticate of the ways to authenticate (or fail to)."""
    admin = keys.get("admin", "")
    carol = keys.get("carol", "")
    cases = [
        ("no credentials", "/users/current.json", None, {}),
        ("unknown key", "/users/current.json", "0123456789abcdef", {}),
        ("key parameter", "/users/current.json?key=" + carol, None, {}),
        ("bad key characters", "/users/current.json", "bad-key!", {}),
        ("basic password", "/users/current.json", None, basic("carol", a.carol_password)),
        ("basic wrong password", "/users/current.json", None, basic("carol", "wrong")),
        ("basic api key", "/users/current.json", None, basic(carol, "x")),
        ("switch user", "/users/current.json", admin, {"X-Redmine-Switch-User": "carol"}),
        ("switch to unknown", "/users/current.json", admin, {"X-Redmine-Switch-User": "nobody"}),
        ("switch by non-admin", "/users/current.json", carol, {"X-Redmine-Switch-User": "admin"}),
    ]
    failures = 0
    for name, path, key, headers in cases:
        if "basic" in name and not a.carol_password:
            continue
        ts, tb, th = get(a.tickets, path, key, headers, full=True)
        rs, rb, rh = get(a.redmine, path, key, headers, full=True)
        tw, rw = th.get("WWW-Authenticate"), rh.get("WWW-Authenticate")
        tn = normalize(tb, a.tickets) if ts < 300 else None
        rn = normalize(rb, a.redmine) if rs < 300 else None
        if (ts, tw, tn) != (rs, rw, rn):
            failures += 1
            print(f"DIFF auth '{name}': tickets {ts} {tw}, redmine {rs} {rw}")
    # anonymous access is not supported (DESIGN.md 5.9): 401 even when login_required is off
    s, _, h = get(a.tickets, "/issues.json", None, {}, full=True)
    if (s, h.get("WWW-Authenticate")) != (401, 'Basic realm="Redmine API"'):
        failures += 1
        print(f"DIFF auth 'anonymous': tickets {s}")
    return failures, len(cases) + 1


def normalize(body, base):
    if not body.strip():
        return None
    try:
        data = json.loads(body)
    except ValueError:
        return "<not JSON>"
    text = json.dumps(data, ensure_ascii=False)
    return text.replace(base.rstrip("/"), "<base>")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--tickets", required=True)
    ap.add_argument("--redmine", required=True)
    ap.add_argument("--key", action="append", default=[], help="name=API key (repeatable)")
    ap.add_argument("--url", action="append")
    ap.add_argument("--show", action="store_true")
    ap.add_argument("--carol-password", default="", help="carol's password, for the HTTP Basic checks")
    a = ap.parse_args()
    users = [k.split("=", 1) for k in a.key] or [["anonymous", ""]]
    paths = a.url or PATHS
    failures = 0
    for name, key in users:
        for path in paths:
            ts, tb = get(a.tickets, path, key)
            rs, rb = get(a.redmine, path, key)
            tn = normalize(tb, a.tickets) if ts < 300 else None
            rn = normalize(rb, a.redmine) if rs < 300 else None
            if ts == rs and tn == rn:
                continue
            failures += 1
            print(f"DIFF {name} {path}: tickets {ts}, redmine {rs}")
            if a.show:
                print("  tickets:", (tn or tb)[:3000])
                print("  redmine:", (rn or rb)[:3000])
    total = len(users) * len(paths)
    if not a.url:
        f, n = auth_checks(a, dict(users))
        failures += f
        total += n
    print(f"{total - failures}/{total} equal")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
