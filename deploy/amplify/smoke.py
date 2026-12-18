#!/usr/bin/env python3
"""Prueba las imágenes con el emulador de Lambda, datos ficticios y H2 en memoria."""
import argparse
import base64
import json
from pathlib import Path
import secrets
import subprocess
import time
from urllib import request

ORIGIN = "https://preview.example.test"


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


def event(method, path, query="", headers=None, data=None):
    host = "local.lambda-url.us-east-1.on.aws"
    http = {"method": method, "path": path, "protocol": "HTTP/1.1",
            "sourceIp": "127.0.0.1", "userAgent": "smoke"}
    return {
        "version": "2.0", "routeKey": "$default", "rawPath": path, "rawQueryString": query,
        "headers": {"host": host, "origin": ORIGIN, **(headers or {})},
        "requestContext": {"accountId": "anonymous", "apiId": "local", "domainName": host,
                           "domainPrefix": "local", "http": http, "requestId": "smoke",
                           "routeKey": "$default", "stage": "$default", "timeEpoch": int(time.time()*1000)},
        "body": json.dumps(data) if data is not None else None, "isBase64Encoded": False,
    }


def invoke(endpoint, payload):
    req = request.Request(endpoint, data=json.dumps(payload).encode(),
                          headers={"Content-Type": "application/json"})
    with request.urlopen(req, timeout=100) as response:
        return json.load(response)


def invoke_http(endpoint, payload, status=200):
    result = invoke(endpoint, payload)
    if result.get("statusCode") != status:
        raise RuntimeError(f"{payload.get('rawPath', 'evento')} HTTP {result.get('statusCode')}, "
                           f"se esperaba {status}. Tipo de error {result.get('errorType')}")
    body = result.get("body", "")
    if result.get("isBase64Encoded"):
        body = base64.b64decode(body)
    return result.get("headers", {}), body


def check_api(endpoint, password):
    headers, body = invoke_http(endpoint, event("GET", "/api/products", "page=0&size=12"))
    assert json.loads(body)["data"]["totalElements"] == 0
    assert headers["access-control-allow-origin"] == ORIGIN
    invoke_http(endpoint, event("POST", "/events", data={"task": "cleanup"}), 403)
    path = "/api/products/upload-signatures"
    query = "images=1&video=true"
    invoke_http(endpoint, event("POST", path, query), 403)
    _, login = invoke_http(endpoint, event("POST", "/api/auth/login",
                                           headers={"content-type": "application/json"},
                                           data={"email": "local@example.test", "password": password}))
    token = json.loads(login)["data"]["token"]
    _, plan = invoke_http(endpoint, event("POST", path, query, {"authorization": "Bearer " + token}))
    plan = json.loads(plan)["data"]
    assert len(plan["images"]) == 1 and plan["video"]["signature"]
    print("API OK · catálogo, CORS, aislamiento de /events, login y firma de foto y video")


def run(task, image, emulator):
    password = secrets.token_hex(15)
    env = {
        "PORT": "8081", "AWS_LWA_PORT": "8081", "AWS_LAMBDA_FUNCTION_TIMEOUT": "90",
        "SPRING_PROFILES_ACTIVE": "local,lambda", "APP_LAMBDA_TASK": task,
        "SPRING_H2_CONSOLE_ENABLED": "false", "SPRING_JPA_SHOW_SQL": "false",
        "SPRING_DATASOURCE_URL": "jdbc:h2:mem:smoke;MODE=Oracle;DB_CLOSE_DELAY=-1",
        "LOCAL_ADMIN_EMAIL": "local@example.test", "LOCAL_ADMIN_PASSWORD": password,
        "JWT_SECRET": secrets.token_hex(64), "WHATSAPP_NOTIFICATIONS_ENABLED": "false",
        "LOGGING_LEVEL_COM_NOVEDADESLZ": "WARN", "FLYWAY_ENABLED": "false",
    }
    if task == "api":
        env.update(CLOUDINARY_CLOUD_NAME="example", CLOUDINARY_API_KEY="test",
                   CLOUDINARY_API_SECRET="fake", CORS_ALLOWED_ORIGINS=ORIGIN)
    else:
        env.update(AWS_LWA_PASS_THROUGH_PATH="/events", AWS_LWA_ERROR_STATUS_CODES="400-599")
    args = [arg for k, v in env.items() for arg in ("-e", f"{k}={v}")]
    cid = docker("run", "-d", "--read-only", "--tmpfs", "/tmp:rw,size=128m", "--memory", "2g",
                 "-p", "127.0.0.1::8080", "-v", f"{emulator}:/aws-lambda-rie:ro",
                 "--entrypoint", "/aws-lambda-rie", *args, image, "java", "-jar", "/app/backend.jar")
    try:
        address = docker("port", cid, "8080/tcp")
        endpoint = f"http://{address}/2015-03-31/functions/function/invocations"
        time.sleep(1)
        if task == "api":
            check_api(endpoint, password)
        else:
            # Para eventos de Scheduler, el adaptador devuelve directamente el cuerpo JSON.
            assert invoke(endpoint, {"task": "cleanup"}) == {"status": "ok"}
            print("Limpieza OK · evento privado con H2")
    except Exception:
        print("Error en la emulación de", task)
        raise
    finally:
        subprocess.run(["docker", "stop", "-t", "2", cid], stdout=subprocess.DEVNULL, check=True)
        docker("rm", cid)


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Ejecuta la prueba con las comprobaciones de Python activadas.")
    parser = argparse.ArgumentParser()
    parser.add_argument("--rie", type=Path, required=True, help="Ejecutable local aws-lambda-rie para Linux x86_64")
    parser.add_argument("--api", default="storeapi:api")
    parser.add_argument("--cleanup", default="stockcleanup:cleanup")
    args = parser.parse_args()
    emulator = args.rie.resolve(strict=True)
    run("api", args.api, emulator)
    run("cleanup", args.cleanup, emulator)
