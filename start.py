"""同时启动 Java 旅行运行时与独立的网页代理，Ctrl+C 一起停止。"""
import argparse
import http.client
import os
import signal
import shutil
import socket
import subprocess
import sys
import time
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RUNTIME = ROOT / "agent-runtime"
JAR = RUNTIME / "target" / "agent-runtime.jar"
PYTHON = ROOT / "trip-app" / ".venv" / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
HOST = "127.0.0.1"
APP_PORT = 8765


def runtime_command(profile=None):
    env = os.environ.copy()
    if profile:
        env["SPRING_PROFILES_ACTIVE"] = profile
    home = env.get("JAVA_HOME")
    if sys.platform == "darwin":
        result = subprocess.run(["/usr/libexec/java_home", "-F", "-v", "17"], capture_output=True, text=True)
        if result.returncode == 0:
            home = result.stdout.strip()
    if home:
        env["JAVA_HOME"] = home
        env["PATH"] = str(Path(home) / "bin") + os.pathsep + env.get("PATH", "")
    java = shutil.which("java", path=env.get("PATH"))
    if not java:
        sys.exit("未找到 Java，请安装 JDK 17。")
    sources = [RUNTIME / "pom.xml", *RUNTIME.glob("trip-*/pom.xml"),
               *RUNTIME.glob("trip-*/src/main/**/*.java"),
               *RUNTIME.glob("trip-*/src/main/resources/**/*")]
    if not JAR.is_file() or any(p.stat().st_mtime_ns > JAR.stat().st_mtime_ns for p in sources):
        maven = shutil.which("mvn", path=env.get("PATH"))
        if not maven:
            sys.exit("请用 Maven 在 agent-runtime 下执行 mvn package 后重试。")
        print("正在构建 Java 运行时…", flush=True)
        cmd = [maven, "-B", "-ntp", "-q", "-DskipTests", "package"]
        if subprocess.run(cmd, env=env, cwd=RUNTIME).returncode:
            sys.exit("构建失败，请检查上面的 Maven 错误。")
    return [java, "-Dfile.encoding=UTF-8", "-jar", str(JAR)], env


def ready():
    # 通过网页入口检查整条链路，直接访问本机，不读取系统代理。
    conn = http.client.HTTPConnection(HOST, APP_PORT, timeout=0.5)
    try:
        conn.request("GET", "/api/health")
        return conn.getresponse().status == 200
    except (OSError, http.client.HTTPException):
        return False
    finally:
        conn.close()


def main():
    parser = argparse.ArgumentParser(description="启动旅行助手")
    parser.add_argument("--profile", choices=("online", "prod", "test"), help="Spring Boot 环境")
    args = parser.parse_args()
    if not PYTHON.is_file():
        sys.exit("未找到 trip-app/.venv，请先按 README 安装运行环境。")
    stopping = False

    def stop(signum, frame):
        nonlocal stopping
        stopping = True

    for sig in (signal.SIGINT, signal.SIGTERM, getattr(signal, "SIGHUP", None)):
        if sig is not None:
            signal.signal(sig, stop)
    with tempfile.TemporaryDirectory(prefix="trip-agent-") as temp:
        children = {}
        try:
            with socket.socket() as probe:
                if os.name == "posix":
                    probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                try:
                    probe.bind((HOST, APP_PORT))
                except OSError as exc:
                    sys.exit(f"trip-app 无法使用 {HOST}:{APP_PORT}，请检查端口是否已占用。{exc}")
            print("正在启动旅行助手…", flush=True)
            command, env = runtime_command(args.profile)
            # 端口只由 Spring Boot 解析。等待它报告实际端口，避免指向已有的其他服务。
            port_file = Path(temp) / "server.port"
            env["TRIP_PORT_FILE"] = str(port_file)
            runtime = subprocess.Popen(command, cwd=RUNTIME, env=env, start_new_session=True)
            children["agent-runtime"] = runtime
            startup = time.monotonic()
            while not stopping:
                if runtime.poll() is not None:
                    sys.exit(f"agent-runtime 已退出（状态码 {runtime.returncode}）。")
                if port_file.is_file():
                    port = port_file.read_text().strip()
                    if port.isdigit() and 0 < int(port) <= 65535:
                        break
                if time.monotonic() - startup > 60:
                    sys.exit("Spring Boot 启动超时，请检查服务日志。")
                time.sleep(0.1)
            if stopping:
                return
            proxy = [str(PYTHON), "-B", "-m", "uvicorn", "server:app", "--host", HOST, "--port", str(APP_PORT),
                     "--workers", "1", "--no-proxy-headers", "--no-access-log",
                     "--log-level", "warning", "--timeout-graceful-shutdown", "5"]
            proxy_env = {k:v for k,v in os.environ.items() if not k.startswith(("TRIP_", "SPRING_"))}
            proxy_env["TRIP_RUNTIME_PORT"] = port
            children["trip-app"] = subprocess.Popen(proxy, cwd=ROOT/"trip-app", env=proxy_env, start_new_session=True)

            startup = time.monotonic()
            announced = False
            while not stopping:
                for name, process in children.items():
                    if process.poll() is not None:
                        sys.exit(f"{name} 已意外退出（状态码 {process.returncode}）。")
                if not announced:
                    if ready():
                        print(f"请在浏览器打开 http://{HOST}:{APP_PORT}/ ，按 Ctrl+C 退出。", flush=True)
                        announced = True
                    elif time.monotonic() - startup > 60:
                        sys.exit("启动超时，请检查运行时配置。")
                time.sleep(0.2)
        finally:
            for child in reversed(children.values()):
                if child.poll() is None:
                    child.terminate()
            for child in children.values():
                try:
                    child.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()


if __name__ == "__main__":
    main()
