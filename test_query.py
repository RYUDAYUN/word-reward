import subprocess
out = subprocess.check_output(["adb", "shell", "dumpsys", "usagestats"]).decode("utf-8", errors="ignore")
for line in out.splitlines():
    if "MOVE_TO_FOREGROUND" in line or "ACTIVITY_RESUMED" in line:
        print(line)
