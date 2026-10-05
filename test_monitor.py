import subprocess
import time

print("Monitoring app state and usage events...")
out = subprocess.check_output(["adb", "shell", "dumpsys", "activity", "top"]).decode("utf-8", errors="ignore")
print("Top activity:")
for line in out.splitlines():
    if "ACTIVITY" in line:
        print("  ", line)

