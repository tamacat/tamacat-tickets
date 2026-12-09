"""Load test of tamacat-tickets (T-309). Standard library only.

usage: python -I loadtest.py BASE_URL LOGIN PASSWORD_FILE [CONCURRENCY] [REQUESTS_PER_ENDPOINT] [--write | --write-only] [--redmine]
  e.g. python -I docker/loadtest/loadtest.py http://127.0.0.1:8091/tickets carol pw.txt 10 100 --write
       python -I docker/loadtest/loadtest.py http://127.0.0.1:3091 carol pw.txt 10 100 --redmine

Use with the data of load-data.sql (projects load01..load20). Each worker thread has its own
session. Prints latency percentiles per endpoint; no secrets are printed. --write also adds notes
to issues (each worker to its own issues; --write-only does only that): only on a disposable database. --redmine requests the
same pages of Redmine 7.0.3 (HTML) on the same database, for comparison.
"""
import concurrent.futures
import http.cookiejar
import json
import re
import statistics
import sys
import time
import urllib.parse
import urllib.request

args = [a for a in sys.argv[1:] if not a.startswith('--')]
BASE, LOGIN = args[0].rstrip('/'), args[1]
PASSWORD = open(args[2], encoding='utf-8').read().strip()
CONCURRENCY = int(args[3]) if len(args) > 3 else 10
REQUESTS = int(args[4]) if len(args) > 4 else 100
WRITE = '--write' in sys.argv or '--write-only' in sys.argv
WRITE_ONLY = '--write-only' in sys.argv
REDMINE = '--redmine' in sys.argv


def q(params):
    return urllib.parse.urlencode(params, doseq=True)


ENDPOINTS = {
    'projects': '/api/projects',
    'project overview': '/api/projects/load01',
    'issues (open, all projects)': '/api/issues',
    'issues (open, project)': '/api/issues?project=load01',
    'issues (all, updated desc, p.50)': '/api/issues?' + q({'set_filter': 1, 'f[]': 'status_id', 'op[status_id]': '*',
                                                           'sort': 'updated_on:desc', 'page': 50}),
    'issues (subject ~, all)': '/api/issues?' + q({'set_filter': 1, 'f[]': ['status_id', 'subject'], 'op[status_id]': '*',
                                                  'op[subject]': '~', 'v[subject][]': 'timeout'}),
    'issues (group by status)': '/api/issues?' + q({'set_filter': 1, 'f[]': 'status_id', 'op[status_id]': '*', 'group_by': 'status',
                                                   't[]': 'spent_hours'}),
    'issues CSV (project, 1000)': '/api/issues/csv?project=load01',
    'issue (3 journals)': '/api/issues/1050000',
    'search (issues)': '/api/search?' + q({'q': 'timeout', 'issues': 1}),
    'activity (all)': '/api/activity',
    'time entries report': '/api/time_entries/report?' + q({'project': 'load01', 'criteria[]': 'user', 'columns': 'month'}),
    'wiki page': '/api/wiki/load01/page?title=Wiki',
    'wiki page list (2,000)': '/api/wiki/load01/pages',
}

REDMINE_PAGES = {
    'projects': '/projects',
    'project overview': '/projects/load01',
    'issues (open, all projects)': '/issues',
    'issues (open, project)': '/projects/load01/issues',
    'issues (all, updated desc, p.50)': '/issues?' + q({'set_filter': 1, 'f[]': 'status_id', 'op[status_id]': '*',
                                                       'sort': 'updated_on:desc', 'page': 50}),
    'issues (subject ~, all)': '/issues?' + q({'set_filter': 1, 'f[]': ['status_id', 'subject'], 'op[status_id]': '*',
                                              'op[subject]': '~', 'v[subject][]': 'timeout'}),
    'issues (group by status)': '/issues?' + q({'set_filter': 1, 'f[]': 'status_id', 'op[status_id]': '*', 'group_by': 'status',
                                               't[]': 'spent_hours'}),
    'issues CSV (project, 1000)': '/projects/load01/issues.csv',
    'issue (3 journals)': '/issues/1050000',
    'search (issues)': '/search?' + q({'q': 'timeout', 'issues': 1}),
    'activity (all)': '/activity',
    'time entries report': '/projects/load01/time_entries/report?' + q({'criteria[]': 'user', 'columns': 'month'}),
    'wiki page': '/projects/load01/wiki',
    'wiki page list (2,000)': '/projects/load01/wiki/index',
}
if REDMINE:
    ENDPOINTS = REDMINE_PAGES


class RedmineSession:
    """Redmine's sign-in form (authenticity_token) and its pages."""

    def __init__(self):
        jar = http.cookiejar.CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
        page = self.op.open(BASE + '/login').read().decode()
        token = re.search(r'name="authenticity_token" value="([^"]+)"', page).group(1)
        data = q({'authenticity_token': token, 'username': LOGIN, 'password': PASSWORD}).encode()
        r = self.op.open(urllib.request.Request(BASE + '/login', data=data, method='POST'))
        if '/login' in r.geturl():
            raise SystemExit('Redmine sign-in failed')

    def send(self, method, path, body=None):
        return self.op.open(urllib.request.Request(BASE + path, method=method)).read()


class Session:
    def __init__(self):
        jar = http.cookiejar.CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
        self.csrf = re.search(r'"csrfToken":"([^"]+)"', self.op.open(BASE + '/login').read().decode()).group(1)
        body = self.send('POST', '/api/login', {'login': LOGIN, 'password': PASSWORD})
        self.csrf = json.loads(body)['csrfToken']

    def send(self, method, path, body=None):
        data = json.dumps(body).encode() if body is not None else None
        h = {'Accept': 'application/json', 'X-CSRF-Token': self.csrf}
        if data is not None:
            h['Content-Type'] = 'application/json'
        r = self.op.open(urllib.request.Request(BASE + path, data=data, headers=h, method=method))
        return r.read()


def timed(fn):
    t = time.perf_counter()
    try:
        fn()
        ok = True
    except Exception:
        ok = False
    return (time.perf_counter() - t) * 1000, ok


def reader(path, n):
    s = RedmineSession() if REDMINE else Session()
    out = [timed(lambda: s.send('GET', path)) for _ in range(n)]
    return [t for t, _ in out], sum(1 for _, ok in out if not ok)


def writer(worker, n):
    s = Session()
    times, errors = [], 0
    for k in range(n):
        issue = 1000000 + 7 + (worker * 1000 + k) * 13 % 99000
        lock = json.loads(s.send('GET', f'/api/issues/{issue}'))
        lv = lock.get('lockVersion', lock.get('issue', {}).get('lockVersion'))
        t, ok = timed(lambda: s.send('PUT', f'/api/issues/{issue}', {'issue': {'notes': f'load note {worker}-{k}', 'lock_version': str(lv)}}))
        times.append(t)
        errors += 0 if ok else 1
    return times, errors


def run(name, fn):
    per = max(1, REQUESTS // CONCURRENCY)
    start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(CONCURRENCY) as ex:
        results = list(ex.map(lambda w: fn(w, per), range(CONCURRENCY)))
    wall = time.perf_counter() - start
    times = sorted(t for r in results for t in r[0])
    errors = sum(r[1] for r in results)
    p95 = times[max(0, int(len(times) * 0.95) - 1)]
    print(f'{name:34} {statistics.median(times):8.0f} {p95:8.0f} {times[-1]:8.0f} {len(times) / wall:7.1f} {errors}', flush=True)


def main():
    print(f'concurrency={CONCURRENCY} requests/endpoint={REQUESTS} user={LOGIN}')
    print(f'{"endpoint":34} {"p50 ms":>8} {"p95 ms":>8} {"max ms":>8} {"req/s":>7} errors')
    for name, path in ({} if WRITE_ONLY else ENDPOINTS).items():
        run(name, lambda w, n, path=path: reader(path, n))
    if WRITE and not REDMINE:
        run('issue note (PUT)', writer)


main()
