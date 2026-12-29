"""Execute real rules with Auth emulator ID tokens. No admin requests or live endpoints."""
import base64
import json
import uuid
from http.client import HTTPConnection

root = "projects/demo-inner-circle/databases/(default)/documents"
passed = 0


def request(port, path, token=None, data=None):
    connection = HTTPConnection("127.0.0.1", port, timeout=20)
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    try:
        connection.request("POST" if data else "GET", path, json.dumps(data) if data else None, headers)
        response = connection.getresponse()
        body = response.read()
        return response.status, json.loads(body) if body else {}
    finally:
        connection.close()


def account(password=False):
    data = {"returnSecureToken": True}
    if password:
        data.update(email=f"{uuid.uuid4()}@example.invalid", password=str(uuid.uuid4()))
    status, body = request(19099, "/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo-only", data=data)
    assert status == 200, status
    return body["localId"], body["idToken"]


def check(label, token, suffix, body=None, expected=403):
    global passed
    status, result = request(18080, "/v1/" + root + suffix, token, body)
    assert status == expected, (label, status, str(result)[:500])
    print("PASS", status, label)
    passed += 1
    return result


def put(label, token, path, fields, expected=403):
    return check(label, token, ":commit", {"writes": [{"update": {
        "name": root + path, "fields": fields}}]}, expected)


def remove(label, token, expected=403):
    check(label, token, ":commit", {"writes": [{"delete": root + item}]}, expected)


def query(label, token, limit=None, expected=403, **kwargs):
    if limit is not None:
        kwargs["limit"] = limit
    return check(label, token, inbox + ":runQuery",
                 {"structuredQuery": {"from": [{"collectionId": "items"}], **kwargs}}, expected)


def state(value):
    return {"state": {"stringValue": value}}


a, alice = account()
b, bob = account()
c, outsider = account()
d, password = account(True)
pair = f"/accounts/{a}/peers/{b}/pairs/" + uuid.uuid4().hex * 2
inbox = pair + "/inboxes/2"
item = inbox + "/items/" + str(uuid.uuid4())
fields = {"version": {"integerValue": "1"}, "created": {"integerValue": "1234"},
          "payload": {"bytesValue": "AQI="}}
put("no unauthenticated approval", None, pair, state("1"))
put("unrelated approval", outsider, pair, state("1"))
put("wrong auth provider", password, pair.replace("/" + a + "/", "/" + d + "/"), state("1"))
put("same account twice", alice, pair.replace("/" + b + "/", "/" + a + "/"), state("1"))
put("bad mailbox", alice, pair + "x", state("1"))
put("single account activation", alice, pair, state("active"))
put("impersonate other side", bob, pair, state("1"))
put("first approval", alice, pair, state("1"), 200)
put("second approval by first", alice, pair, state("active"))
put("premature write", alice, item, fields)
put("extra membership field", bob, pair, dict(state("active"), user={"stringValue": "x"}))
put("second approval", bob, pair, state("active"), 200)
check("member gets state", alice, pair, expected=200)
check("unrelated state", outsider, pair)
check("no pair enumeration", bob, pair.rsplit("/", 1)[0])
put("write unrelated", outsider, item, fields)
put("self send", bob, item, fields)
put("invalid side", alice, item.replace("inboxes/2", "inboxes/3"), fields)
put("invalid id", alice, item + "x", fields)
put("extra plaintext", alice, item, dict(fields, text={"stringValue": "x"}))
put("version", alice, item, dict(fields, version={"integerValue": "2"}))
put("negative time", alice, item, dict(fields, created={"integerValue": "-1"}))
put("missing payload", alice, item, {k: v for k, v in fields.items() if k != "payload"})
put("wrong type", alice, item, dict(fields, payload={"stringValue": "AQI="}))
put("short payload", alice, item, dict(fields, payload={"bytesValue": "AA=="}))
put("oversize", alice, item, dict(fields, payload={"bytesValue": base64.b64encode(bytes(49153)).decode()}))
put("immutable delivery", alice, item, fields, 200)
put("identical retry", alice, item, fields, 200)
put("sender mutation", alice, item, dict(fields, created={"integerValue": "1235"}))
put("recipient mutation", bob, item, fields)
check("anonymous missing token", None, item)
check("unrelated read", outsider, item)
check("sender read", alice, item)
check("recipient read", bob, item, expected=200)
query("unbounded", bob)
query("too many", bob, 17)
query("offset", bob, 1, offset=2)
query("unrelated query", outsider, 1)
query("sender query", alice, 1)
assert len(query("recipient bounded query", bob, 16, 200)) == 1
remove("unrelated deletion", outsider)
remove("sender deletion", alice)
remove("committed recipient consumption", bob, 200)
check("consumed absent", bob, item, expected=404)
put("pending before revocation", alice, item, fields, 200)
put("unrelated revoke", outsider, pair, state("revoked"))
put("recipient revoke", bob, pair, state("revoked"), 200)
query("revoked query", bob, 1)
check("revoked read", bob, item)
remove("revoked deletion", bob)
put("revoked send", bob, item.replace("inboxes/2", "inboxes/1"), fields)
put("reactivation", alice, pair, state("active"))
check("tombstone deletion", alice, ":commit", {"writes": [{"delete": root + pair}]})
check("unmatched path", alice, "/private/anything")
print(f"{passed} rule checks passed")
