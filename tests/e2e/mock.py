"""Mock Jira Cloud, Confluence Cloud, Jenkins, SonarQube and a GitHub PR store for the kit's end-to-end test.
Run: python3 mock.py <port>. Test control goes through /__admin/* and the fake gh through /__gh/*."""
import base64
import json
import re
import sys
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlparse

LOCK = threading.Lock()
USERS = {"bot@acme.test": ("bot-1", "sdlc bot")}


def now():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000+0000")


S = {
    "issues": {
        "PAY-10": {"summary": "Refunds epic", "type": "Epic", "status": "To Do", "parent": None, "description": "Customers get refunds."},
        "PAY-100": {"summary": "Refunds for paid orders", "type": "Story", "status": "To Do", "parent": "PAY-10",
                    "description": "As a customer I can get a refund within 30 days of payment."},
    },
    "comments": {},
    "links": [],
    "next_issue": 101,
    "spaces": {"PROD": "1001", "ARCH": "1002", "QE": "1003", "PAYDEV": "1004", "ORDERSDEV": "1005"},
    "pages": {},
    "next_page": 5000,
    "attachments": [],
    "ci_round": 0,
    "prs": {},
    "commits": [],
    "files": {},
    "auth_seen": [],
    "history": {},
    "offered": ["To Do", "In Progress", "In Review", "Done"],
    "buttons": {},
    "statuses": [],
    "faults": [],
    "requests": [],
}
next_comment = [9000]


def add_comment(key, body, account, name, edited=False):
    next_comment[0] += 1
    c = {"id": str(next_comment[0]), "body": body, "author": {"accountId": account, "displayName": name},
         "created": now(), "updated": now()}
    if edited:
        c["updated"] = "2099-01-01T00:00:00.000+0000"
    S["comments"].setdefault(key, []).append(c)
    return c


def status_json(name):
    kind = "new" if name in ("To Do", "Backlog") else "done" if name in ("Done", "Cancelled", "Won't Do") else "indeterminate"
    return {"name": name, "id": status_id(name), "statusCategory": {"key": kind}}


def status_id(name):
    if name not in S["statuses"]:
        S["statuses"].append(name)
    return str(10000 + S["statuses"].index(name))


def move_issue(key, to, account, name, mark=None):
    """A change of status, with its line in the issue's history: who made it, from where to where."""
    next_comment[0] += 1
    was = S["issues"][key]["status"]
    S["history"].setdefault(key, []).append({"id": str(next_comment[0]), "author": {"accountId": account, "displayName": name}, "created": now(),
                                             "items": [{"field": "status", "from": status_id(was), "fromString": was, "to": status_id(to), "toString": to}],
                                             **({"historyMetadata": mark} if mark else {})})
    S["issues"][key]["status"] = to


def issue_json(key):
    i = S["issues"][key]
    subs = [{"key": k, "fields": {"summary": v["summary"], "status": status_json(v["status"])}} for k, v in S["issues"].items() if v.get("parent") == key and v["type"] == "Sub-task"]
    f = {"summary": i["summary"], "status": status_json(i["status"]), "issuetype": {"name": i["type"]}, "priority": {"name": "Medium"},
         "assignee": None, "reporter": {"displayName": "Product Owner"}, "labels": [], "description": i.get("description"),
         "subtasks": subs, "issuelinks": [], "comment": {"comments": S["comments"].get(key, [])}}
    if i.get("parent"):
        f["parent"] = {"key": i["parent"]}
    past = S["history"].get(key, [])
    return {"key": key, "fields": f, "changelog": {"startAt": 0, "maxResults": 100, "total": len(past), "histories": past[::-1][:100]}}


def page_json(pid):
    p = S["pages"][pid]
    return {"id": pid, "title": p["title"], "spaceId": S["spaces"][p["space"]], "status": "current",
            "version": {"number": p["version"], "authorId": p.get("author", "")}, "body": {"storage": {"value": p["storage"], "representation": "storage"}},
            "_links": {"webui": "/spaces/%s/pages/%s" % (p["space"], pid)}}


def new_page(space, title, storage, author="po-1"):
    S["next_page"] += 1
    pid = str(S["next_page"])
    S["pages"][pid] = {"title": title, "space": space, "version": 1, "storage": storage, "author": author}
    return pid


def checks(round_no):
    j = "http://127.0.0.1:%d/job/payments/job/PR-1/%d/display/redirect" % (PORT, round_no)
    if round_no == 1:
        return [{"name": "continuous-integration/jenkins/pr-merge", "state": "FAILURE", "bucket": "fail", "link": j, "description": "This commit cannot be built"},
                {"name": "SonarCloud Code Analysis", "state": "FAILURE", "bucket": "fail", "link": "https://sonarcloud.io/x", "description": "Quality Gate failed"},
                {"name": "evil-status", "state": "FAILURE", "bucket": "fail", "link": "https://evil.example/job/x/1/", "description": "posted by someone else"}]
    return [{"name": "continuous-integration/jenkins/pr-merge", "state": "SUCCESS", "bucket": "pass", "link": j, "description": "ok"},
            {"name": "SonarCloud Code Analysis", "state": "SUCCESS", "bucket": "pass", "link": "https://sonarcloud.io/x", "description": "Quality Gate passed"}]


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, obj, code=200, text=None, headers=None):
        body = (text if text is not None else json.dumps(obj)).encode()
        self.send_response(code)
        self.send_header("Content-Type", "text/plain" if text is not None else "application/json")
        self.send_header("Content-Length", str(len(body)))
        # This server closes after every answer. Unless it says so, Java's client may send the next request into the closing connection.
        self.send_header("Connection", "close")
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def user(self):
        a = self.headers.get("Authorization", "")
        if a.startswith("Basic "):
            u = base64.b64decode(a[6:]).decode().split(":")[0]
            return USERS.get(u, ("unknown", u))
        return ("anon", "anon")

    def handle_any(self, method):
        u = urlparse(self.path)
        path, q = u.path, {k: v[0] for k, v in parse_qs(u.query).items()}
        raw = self.body()
        with LOCK:
            S["requests"].append(method + " " + path)
            try:
                fault = next((f for f in S["faults"] if f["times"] > 0 and re.search(f["call"], method + " " + path)), None)
                if fault:
                    fault["times"] -= 1
                    if fault.get("done"):
                        # the work is done, and its answer is lost on the way
                        send, self.send = self.send, lambda *a, **k: None
                        try:
                            self.route(method, path, q, raw)
                        finally:
                            self.send = send
                    return self.send({"errorMessages": ["busy"]}, fault["status"], headers=fault.get("headers"))
                return self.route(method, path, q, raw)
            except KeyError as e:
                return self.send({"errorMessages": ["not found: %s" % e]}, 404)

    def do_GET(self):
        self.handle_any("GET")

    def do_POST(self):
        self.handle_any("POST")

    def do_PUT(self):
        self.handle_any("PUT")

    def route(self, m, path, q, raw):
        data = json.loads(raw) if raw and raw[:1] in (b"{", b"[") else {}
        if path == "/__admin/state":
            return self.send({k: v for k, v in S.items() if k != "requests"} | {"requests": S["requests"][-400:]})
        if path == "/__admin/comment":
            return self.send(add_comment(data["key"], data["body"], data["accountId"], data["name"], data.get("edited", False)))
        if path == "/__admin/page":
            return self.send({"id": new_page(data["space"], data["title"], data["storage"])})
        if path == "/__admin/edit":
            p = S["pages"][data["id"]]
            p["version"] += 1
            p["storage"] += data["append"]
            p["author"] = data.get("author", "editor-1")
            return self.send({"version": p["version"]})
        if path == "/__admin/hide":
            # issues the search leaves out, as Jira's search does for a while after a create
            S["hidden"] = data.get("keys", [])
            return self.send({})
        if path == "/__admin/status":
            move_issue(data["key"], data["status"], data.get("accountId", "lead-1"), data.get("name", "Ann Lee"))
            return self.send({})
        if path == "/__admin/offered":
            # buttons: the name of the button that leads to a status, where it is not the status' own
            S["offered"], S["buttons"] = data["statuses"], data.get("buttons", {})
            return self.send({})
        if path == "/__admin/faults":
            # [{"call": pattern of "METHOD path", "status": 429, "times": 1, "headers": {...}, "done": true when Jira did the work and only the answer is lost}]
            S["faults"] = data["faults"]
            return self.send({})
        if path == "/__admin/drop":
            S["issues"].pop(data["key"], None)
            return self.send({})
        if path == "/__admin/ci":
            S["ci_round"] = data.get("round", S["ci_round"])
            S["ci_auto"] = data.get("auto", False)
            # open: so many more checks that have not ended; gate: another answer of SonarQube than the round's ("" for a 404, "html" for a login page); report: "html" for a login page
            # in place of Jenkins' test report
            S["ci_open"], S["ci_gate"], S["ci_report"] = data.get("open", 0), data.get("gate"), data.get("report")
            S["ci_heads"], S["gh_views"] = [], 0
            return self.send({})
        if path == "/__gh/views":
            S["gh_views"] = S.get("gh_views", 0) + 1
            return self.send({"n": S["gh_views"]})
        if path == "/__gh/prs":
            return self.send(list(S["prs"].values()))
        if path == "/__gh/pr" and "number" in q:
            return self.send(next((p for p in S["prs"].values() if str(p["number"]) == q["number"]), {}))
        if path == "/__gh/pr":
            if m == "POST":
                S["prs"][data["branch"]] = {"number": 1, "url": "https://github.test/acme/payments/pull/1", "state": "OPEN", "title": data["title"], "headRefOid": data["head"], "headRefName": data["branch"], "isDraft": False}
            elif m == "PUT":
                S["prs"][data["branch"]].update(data["fields"])
            return self.send(S["prs"].get(q.get("branch", data.get("branch", "")), {}))
        if path == "/__gh/commits" and m == "POST":
            S["commits"] = data["commits"]
            return self.send({})
        if path == "/__gh/repo":
            if q.get("kind") == "branches":
                return self.send([{"name": "develop"}] if any(c["repo"] == q["repo"] for c in S["commits"]) else [])
            return self.send([{"sha": c["sha"], "commit": {"message": c["message"]}} for c in S["commits"] if c["repo"] == q["repo"]] if q.get("page") == "1" else [])
        if path == "/__gh/commits":
            words = [w.strip('"') for w in q.get("q", "").split() if not w.startswith("org:")]
            items = [{"sha": c["sha"], "repository": {"full_name": c["repo"]}, "commit": {"message": c["message"]}}
                     for c in S["commits"] if c.get("searchable", True) and all(w in c["message"] for w in words)]
            return self.send({"total_count": len(items), "items": items})
        if path == "/__gh/files" and m == "POST":
            S["files"].update(data["files"])
            return self.send({})
        if path == "/__gh/file":
            f = S["files"].get(q.get("ref", ""))
            return self.send(None, 200, text=f) if f is not None else self.send({"message": "Not Found"}, 404)
        # the host's record of one pull request, for the fetch step of the report workflow: set by the test, read by the fake gh page by page
        if path == "/__gh/host" and m == "POST":
            S["host"], S["host_calls"] = data, []
            return self.send({})
        if path == "/__gh/host":
            h, kind, page, per = S.get("host") or {}, q.get("kind", ""), int(q.get("page", "1")), int(q.get("per_page", "30"))
            S.setdefault("host_calls", []).append([kind, page, per])
            if q.get("repo") != h.get("repo") or q.get("number") != str(h.get("number")) or kind not in h:
                return self.send({"message": "Not Found"}, 404)
            if h.get("fail", {}).get(kind) == page:
                return self.send({"message": "Server Error"}, 502)
            if kind in h.get("empty", []):
                return self.send(None, text="")
            if kind == "pull":
                return self.send(h["pull"])
            return self.send({"items": h[kind][(page - 1) * per:page * per], "next": page * per < len(h[kind])})
        if path == "/__gh/checks":
            head = q.get("head", "")
            if S.get("ci_auto") and head and S["prs"]:
                if head not in S["ci_heads"]:
                    S["ci_heads"].append(head)
                S["ci_round"] = S["ci_heads"].index(head) + 1
            waiting = [{"name": "slow-%d" % i, "state": "IN_PROGRESS", "bucket": "pending", "link": "", "description": ""} for i in range(S.get("ci_open", 0))]
            return self.send((checks(S["ci_round"]) if S["ci_round"] else []) + waiting)
        if path == "/rest/api/2/myself":
            acc, name = self.user()
            return self.send({"accountId": acc, "displayName": name})
        if re.match(r"^/rest/api/2/project/[A-Z]+/statuses$", path):
            return self.send([{"name": "Story", "statuses": [status_json(n) for n in S["statuses"]]}])
        mt = re.match(r"^/rest/api/2/issue/([^/]+)(/(comment|transitions|remotelink))?$", path)
        if mt:
            key, sub = unquote(mt.group(1)), mt.group(3)
            if key not in S["issues"]:
                return self.send({"errorMessages": ["Issue does not exist"]}, 404)
            if sub is None:
                return self.send(issue_json(key))
            if sub == "comment" and m == "GET":
                cs = S["comments"].get(key, [])
                start = int(q.get("startAt", 0))
                return self.send({"comments": cs[start:start + 100], "total": len(cs), "startAt": start})
            if sub == "comment":
                acc, name = self.user()
                return self.send(add_comment(key, data["body"], acc, name), 201)
            if sub == "transitions" and m == "GET":
                return self.send({"transitions": [{"id": str(i), "name": S["buttons"].get(n, n), "to": status_json(n)} for i, n in enumerate(S["offered"], 11)]})
            if sub == "transitions":
                tid = int(data["transition"]["id"])
                move_issue(key, S["offered"][tid - 11], *self.user(), data.get("historyMetadata"))
                return self.send(None, 204, text="")
            if sub == "remotelink":
                # as Jira: a second link with the same globalId takes the place of the first
                S["links"] = [ln for ln in S["links"] if (ln["key"], ln["id"]) != (key, data.get("globalId"))] + [{"key": key, "id": data.get("globalId"), "url": data["object"]["url"]}]
                return self.send({"id": 1}, 201)
        if path == "/rest/api/2/issue" and m == "POST":
            f = data["fields"]
            key = "PAY-%d" % S["next_issue"]
            S["next_issue"] += 1
            S["issues"][key] = {"summary": f["summary"], "type": f.get("issuetype", {}).get("name", "Sub-task"), "status": "To Do",
                                "parent": (f.get("parent") or {}).get("key"), "description": f.get("description")}
            return self.send({"id": key, "key": key}, 201)
        if path in ("/rest/api/3/search/jql", "/rest/api/2/search"):
            mp_ = re.match(r"^parent\s*=\s*(\S+)$", (data.get("jql") or "").strip())
            keys = [k for k, v in S["issues"].items() if v.get("parent") == mp_.group(1)] if mp_ else list(S["issues"])
            keys = [k for k in keys if k not in S.get("hidden", [])]
            # Pages as Jira does: Cloud with nextPageToken and isLast, Server and Data Center with startAt and total.
            size = int(data.get("maxResults") or 50)
            if path == "/rest/api/2/search":
                start = int(data.get("startAt") or 0)
                return self.send({"issues": [issue_json(k) for k in keys[start:start + size]], "startAt": start, "total": len(keys)})
            start = int(data.get("nextPageToken") or 0)
            more = start + size < len(keys)
            page = {"issues": [issue_json(k) for k in keys[start:start + size]], "isLast": not more}
            if more:
                page["nextPageToken"] = str(start + size)
            return self.send(page)
        if path == "/wiki/rest/api/search":
            mt2 = re.search(r'title ~ "\\"([^\\"]+)\\""', q["cql"])
            if not mt2:
                return self.send({"results": []})
            want = mt2.group(1)
            res = [{"content": {"id": pid, "title": p["title"], "space": {"key": p["space"]}, "version": {"number": p["version"]},
                                "_links": {"webui": "/spaces/%s/pages/%s" % (p["space"], pid)}}} for pid, p in S["pages"].items() if want in p["title"]]
            return self.send({"results": res})
        if path == "/wiki/api/v2/spaces":
            k = q["keys"]
            return self.send({"results": [{"id": S["spaces"][k], "key": k}] if k in S["spaces"] else []})
        ms = re.match(r"^/wiki/api/v2/spaces/(\d+)$", path)
        if ms:
            key = next(k for k, v in S["spaces"].items() if v == ms.group(1))
            return self.send({"id": ms.group(1), "key": key})
        if path == "/wiki/api/v2/pages" and m == "GET":
            space = next(k for k, v in S["spaces"].items() if v == q["space-id"])
            res = [page_json(pid) for pid, p in S["pages"].items() if p["space"] == space and p["title"] == q["title"]]
            return self.send({"results": res})
        if path == "/wiki/api/v2/pages" and m == "POST":
            space = next(k for k, v in S["spaces"].items() if v == data["spaceId"])
            return self.send(page_json(new_page(space, data["title"], data["body"]["value"], self.user()[0])))
        mp = re.match(r"^/wiki/api/v2/pages/(\d+)$", path)
        if mp and m == "GET":
            return self.send(page_json(mp.group(1)))
        if mp and m == "PUT":
            p = S["pages"][mp.group(1)]
            assert data["version"]["number"] == p["version"] + 1, "version conflict"
            p.update(version=data["version"]["number"], storage=data["body"]["value"], title=data["title"], author=self.user()[0])
            return self.send(page_json(mp.group(1)))
        ma = re.match(r"^/wiki/rest/api/content/(\d+)/child/attachment$", path)
        if ma:
            name = re.search(rb'filename="([^"]+)"', raw).group(1).decode()
            S["attachments"].append({"page": ma.group(1), "file": name, "bytes": len(raw)})
            return self.send({"results": [{"id": "att1", "title": name}]})
        if path == "/api/json":
            return self.send({"mode": "NORMAL"})
        if path == "/api/authentication/validate":
            return self.send({"valid": True})
        if re.match(r"^/job/qe-holdout/(lastCompletedBuild|\d+)/testReport/api/json$", path):
            S["auth_seen"].append(["holdout", path, self.headers.get("Authorization", "")[:12]])
            return self.send({"suites": [{"cases": [
                {"className": "qe.RefundHoldoutTest", "name": "TS-01 paid order refunded", "status": "PASSED"},
                {"className": "qe.RefundHoldoutTest", "name": "TS-02 day 31 boundary", "status": "FAILED", "errorDetails": "expected 409 for input SECRET-INPUT-42"},
                {"className": "qe.Smoke", "name": "health", "status": "PASSED"}]}]})
        mj = re.match(r"^/job/payments/job/PR-1/(\d+)/(testReport/api/json|consoleText)$", path)
        if mj:
            S["auth_seen"].append(["jenkins", path, self.headers.get("Authorization", "")[:12]])
            if S.get("ci_report") == "html" and mj.group(2) != "consoleText":
                return self.send(None, text="<!DOCTYPE html><html>Log in to Jenkins</html>")
            if mj.group(1) == "1" and mj.group(2) == "consoleText":
                return self.send(None, text="[Pipeline] { (Build and test)\n[INFO] Tests run: 4, Failures: 0\n[Pipeline] { (SonarQube)\n[ERROR] Quality Gate failed: new_coverage 30.0 < 80\nERROR: script returned exit code 1\n")
            if mj.group(2) == "consoleText":
                return self.send(None, text="[Pipeline] { (Build and test)\nFinished: SUCCESS\n")
            return self.send(None, 404, text="")
        if path.startswith("/api/"):
            S["auth_seen"].append(["sonar", path, self.headers.get("Authorization", "")[:12]])
            red = S["ci_round"] == 1
            if S.get("ci_gate") == "html":
                return self.send(None, text="<!DOCTYPE html><html>Log in to SonarQube</html>")
            if path == "/api/qualitygates/project_status" and S.get("ci_gate") is not None:
                return self.send({"projectStatus": {"status": S["ci_gate"], "conditions": []}}, 200 if S["ci_gate"] else 404)
            if path == "/api/qualitygates/project_status":
                return self.send({"projectStatus": {"status": "ERROR" if red else "OK", "conditions": [
                    {"status": "ERROR" if red else "OK", "metricKey": "new_coverage", "comparator": "LT", "errorThreshold": "80", "actualValue": "30.0" if red else "92.0"}]}})
            if path == "/api/issues/search":
                return self.send({"issues": [] if S.get("ci_auto") else ([{"component": "acme:payments:src/main/java/com/acme/payments/refund/api/RefundController.java", "line": 21,
                                              "severity": "MAJOR", "type": "CODE_SMELL", "rule": "java:S1186", "message": "Add a nested comment explaining why this method is empty"}] if red else [])})
            if path == "/api/measures/component_tree":
                return self.send({"components": ([{"path": "src/main/java/com/acme/payments/discount/service/DiscountService.java",
                                                  "measures": [{"metric": "new_uncovered_lines", "period": {"value": "4"}}, {"metric": "new_coverage", "period": {"value": "30.0"}}]}] if S.get("ci_auto") else
                                                  [{"path": "src/main/java/com/acme/payments/refund/api/RefundController.java",
                                                  "measures": [{"metric": "new_uncovered_lines", "period": {"value": "11"}}, {"metric": "new_coverage", "period": {"value": "30.0"}}]}]) if red else []})
        return self.send({"errorMessages": ["no mock for %s %s" % (m, path)]}, 404)


if __name__ == "__main__":
    PORT = int(sys.argv[1])
    ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
