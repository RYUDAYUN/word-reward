package com.reward.wordgame.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.reward.wordgame.MainActivity
import com.reward.wordgame.databinding.ActivityLockOverlayBinding
import com.reward.wordgame.service.AppLogger
import com.reward.wordgame.service.ParentPinManager
import com.reward.wordgame.service.RewardPreferencesManager
import com.reward.wordgame.service.SecurityGuardManager

/**
 * 0분이거나 게임 앱 접근 / 삭제·보안 설정 변조 시도 시 화면 전체를 가리는 락 화면
 * - 단어 공부하러 가기
 * - 전화 / 긴급전화 걸기
 * - 홈 화면으로 나가기
 * - 부모님 PIN 번호로 시간 긴급 충전 또는 보호자 설정 모드 일시 해제
 */
class LockOverlayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TAMPER_BLOCK = "EXTRA_TAMPER_BLOCK"
        const val EXTRA_TAMPER_REASON = "EXTRA_TAMPER_REASON"
    }

    private lateinit var binding: ActivityLockOverlayBinding
    private lateinit var pinManager: ParentPinManager
    private lateinit var rewardManager: RewardPreferencesManager
    private var isTamperBlock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLockOverlayBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pinManager = ParentPinManager(this)
        rewardManager = RewardPreferencesManager(this)

        applyIntentState(intent)

        // 1. 단어 공부하러 가기
        binding.btnGoStudy.setOnClickListener {
            AppLogger.logUx("LOCK_GO_STUDY_CLICKED", "잠금 화면에서 '단어 공부하러 가기' 선택")
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            startActivity(intent)
            finish()
        }

        // 1-2. 전화 / 긴급전화 걸기
        binding.btnEmergencyCall.setOnClickListener {
            try {
                val dialIntent = Intent(Intent.ACTION_DIAL).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(dialIntent)
            } catch (_: Exception) {
                Toast.makeText(this, "전화 앱을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
            }
        }

        // 2. 홈으로 나가기
        binding.btnGoHome.setOnClickListener {
            AppLogger.logUx("LOCK_GO_HOME_CLICKED", "잠금 화면에서 '홈으로 나가기' 선택")
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(homeIntent)
            finish()
        }

        // 3. 부모님 PIN 번호로 풀기
        binding.btnParentUnlock.setOnClickListener {
            AppLogger.logUx("LOCK_PIN_DIALOG_OPENED", "잠금 화면에서 '보호자 PIN 다이얼로그' 열기")
            showPinDialog()
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            applyIntentState(intent)
        }
    }

    private fun applyIntentState(intent: Intent) {
        isTamperBlock = intent.getBooleanExtra(EXTRA_TAMPER_BLOCK, false)
        val tamperReason = intent.getStringExtra(EXTRA_TAMPER_REASON)
        val blockedPkg = intent.getStringExtra("BLOCKED_PACKAGE") ?: ""

        if (isTamperBlock) {
            binding.tvLockTitle.text = "🛡️ 앱 삭제/설정 변경 차단"
            binding.tvBlockedAppName.text = tamperReason
                ?: "앱 삭제 및 보안 설정 변경은\n보호자 PIN 인증이 필요합니다!"
        } else {
            binding.tvLockTitle.text = "게임 시간이 모두 끝났어요!"
            if (blockedPkg.isNotEmpty()) {
                binding.tvBlockedAppName.text = "현재 게임/앱 이용 시간이 종료되었습니다.\n단어 공부를 하면 시간이 다시 충전돼요!"
                AppLogger.logBlocker(
                    "LOCK_OVERLAY_SHOWN",
                    "잠금 화면 표시됨 (차단 앱: $blockedPkg)",
                    mapOf("package" to blockedPkg)
                )
            }
        }
    }

    private fun showPinDialog() {
        val lockoutSec = pinManager.getLockoutRemainingSeconds()
        if (lockoutSec > 0) {
            Toast.makeText(
                this,
                "⏳ 비밀번호 5회 오류로 ${lockoutSec}초 후 다시 시도할 수 있어요.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "보호자 6자리 PIN 입력"
            textAlignment = EditText.TEXT_ALIGNMENT_CENTER
        }

        val dialogMessage = if (isTamperBlock) {
            "보호자 비밀번호를 입력하면 3분간 '보호자 설정 모드'가 활성화되어 설정/삭제 차단이 일시 해제됩니다."
        } else {
            "보호자 비밀번호를 입력하면 30분 보너스 시간이 충전됩니다."
        }

        AlertDialog.Builder(this)
            .setTitle("🔑 보호자 인증")
            .setMessage(dialogMessage)
            .setView(input)
            .setPositiveButton("해제") { _, _ ->
                val entered = input.text.toString().trim()
                if (pinManager.verifyPin(entered)) {
                    if (isTamperBlock) {
                        SecurityGuardManager.enableParentBypass(this)
                        Toast.makeText(
                            this,
                            "🔓 보호자 설정 모드 활성화! (3분간 설정/삭제 차단 해제)",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        val state = rewardManager.loadState()
                        state.todayEarnedMinutes += 30
                        rewardManager.saveState(state)
                        AppLogger.logBlocker(
                            "PARENT_PIN_UNLOCK_SUCCESS",
                            "보호자 PIN 인증 성공 - 보너스 30분 긴급 충전됨",
                            mapOf("bonusMinutes" to 30, "totalMinutes" to state.todayEarnedMinutes)
                        )
                        Toast.makeText(this, "✅ 잠금 해제! 보너스 30분이 충전되었습니다.", Toast.LENGTH_LONG).show()
                    }
                    finish()
                } else {
                    val remLock = pinManager.getLockoutRemainingSeconds()
                    AppLogger.logBlocker("PARENT_PIN_UNLOCK_FAIL", "보호자 PIN 번호 불일치 입력 시도")
                    val msg = if (remLock > 0) {
                        "🔒 비밀번호 5회 연속 오류로 ${remLock}초간 잠깁니다."
                    } else {
                        "❌ 비밀번호가 올바르지 않습니다."
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    override fun onBackPressed() {
        // 뒤로가기 누르면 튕겨서 홈으로 이동
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(homeIntent)
        finish()
    }
}
