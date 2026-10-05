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
import com.reward.wordgame.service.ParentPinManager
import com.reward.wordgame.service.RewardPreferencesManager

/**
 * 0분이거나 게임 앱 접근 시 화면 전체를 가리는 락 화면
 * - 단어 공부하러 가기
 * - 홈 화면으로 나가기
 * - 부모님 PIN 번호로 시간 긴급 충전/잠금 해제
 */
class LockOverlayActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLockOverlayBinding
    private lateinit var pinManager: ParentPinManager
    private lateinit var rewardManager: RewardPreferencesManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLockOverlayBinding.inflate(layoutInflater)
        setContentView(binding.root)

        pinManager = ParentPinManager(this)
        rewardManager = RewardPreferencesManager(this)

        val blockedPkg = intent.getStringExtra("BLOCKED_PACKAGE") ?: ""
        if (blockedPkg.isNotEmpty()) {
            binding.tvBlockedAppName.text = "현재 게임/앱 이용 시간이 종료되었습니다.\n단어 공부를 하면 시간이 다시 충전돼요!"
        }

        // 1. 단어 공부하러 가기
        binding.btnGoStudy.setOnClickListener {
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            startActivity(intent)
            finish()
        }

        // 2. 홈으로 나가기
        binding.btnGoHome.setOnClickListener {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(homeIntent)
            finish()
        }

        // 3. 부모님 PIN 번호로 풀기
        binding.btnParentUnlock.setOnClickListener {
            showPinDialog()
        }
    }

    private fun showPinDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "보호자 6자리 PIN 입력"
            textAlignment = EditText.TEXT_ALIGNMENT_CENTER
        }

        AlertDialog.Builder(this)
            .setTitle("🔑 보호자 인증")
            .setMessage("보호자 비밀번호를 입력하면 30분 보너스 시간이 충전됩니다.")
            .setView(input)
            .setPositiveButton("해제") { _, _ ->
                val entered = input.text.toString().trim()
                if (pinManager.verifyPin(entered)) {
                    val state = rewardManager.loadState()
                    state.todayEarnedMinutes += 30
                    rewardManager.saveState(state)
                    Toast.makeText(this, "✅ 잠금 해제! 보너스 30분이 충전되었습니다.", Toast.LENGTH_LONG).show()
                    finish()
                } else {
                    Toast.makeText(this, "❌ 비밀번호가 올바르지 않습니다.", Toast.LENGTH_SHORT).show()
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
