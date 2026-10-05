adb shell "run-as com.reward.wordgame cat /data/data/com.reward.wordgame/shared_prefs/word_reward_app_prefs.xml" 2>/dev/null || \
adb shell "cat /data/user/0/com.reward.wordgame/shared_prefs/word_reward_app_prefs.xml"
