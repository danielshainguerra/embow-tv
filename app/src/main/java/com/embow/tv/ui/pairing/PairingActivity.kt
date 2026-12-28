package com.embow.tv.ui.pairing

import android.content.Intent
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.embow.tv.BuildConfig
import com.embow.tv.R
import com.embow.tv.data.network.ApiClient
import com.embow.tv.data.repository.EmbowRepository
import com.embow.tv.data.storage.SecureStorage
import com.embow.tv.databinding.ActivityPairingBinding
import com.embow.tv.ui.player.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * F2 · Pairing, with the approved EMBOW Venue screen design.
 *
 * The pairing code is minted by the SERVER (pair-device) and only
 * then displayed. The previous version invented a random code
 * locally, so the code on screen could never match the one the
 * venue enters in the panel and activation was impossible.
 *
 * The screen has the states of the approved mock — A: the code,
 * huge (Inter Tight Light, middle-dot separator); B: "ESPERANDO
 * ACTIVACIÓN", with the code kept small while polling continues —
 * plus state C, "SIN CONEXIÓN", in the same glass language: when
 * pair-device cannot be reached the panel says so clearly and
 * keeps retrying, instead of the old silent empty white box (an
 * APK once shipped with placeholder Supabase config and could
 * never mint a code). The old QR box and the on-screen Device ID
 * line are gone: the mock carries neither.
 *
 * F2d adds state D, "SESIÓN CERRADA", behind the «Cerrar» button
 * in the header: closing cancels every job on this screen and
 * terminates the pairing session server-side (cancel-pairing —
 * the session goes EXPIRED and its token is wiped in the act, so
 * the code on screen can never be reused). «Nuevo código» starts
 * a fresh attempt.
 */
class PairingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPairingBinding
    private lateinit var repository: EmbowRepository
    private var pairingCode: String = ""

    // F2d · Job handles so «Cerrar» can actually stop everything
    // this screen has running (the F2 version fired anonymous
    // coroutines that could not be cancelled).
    private var pairJob: Job? = null
    private var pollingJob: Job? = null
    private var waitingJob: Job? = null

    @Volatile
    private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPairingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val secureStorage = SecureStorage(this)
        val apiClient = ApiClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY
        )
        repository = EmbowRepository(apiClient, secureStorage)

        binding.btnClosePairing.setOnClickListener { closePairing() }
        binding.btnNewCode.setOnClickListener {
            closed = false
            setupPairing()
        }

        if (repository.isDeviceActivated()) {
            validateAndNavigate()
            return
        }

        setupPairing()
    }

    /**
     * F2d · «Cerrar»: stop polling/retries NOW, kill the session
     * on the server (best effort — the screen closes even without
     * a connection; an unreached session still dies on its own
     * 10-minute TTL) and land on the closed state.
     */
    private fun closePairing() {
        if (closed) return
        closed = true
        val code = pairingCode
        pairJob?.cancel()
        pollingJob?.cancel()
        waitingJob?.cancel()
        if (code.isNotEmpty()) {
            lifecycleScope.launch {
                repository.cancelPairing(code)
            }
        }
        pairingCode = ""
        showClosedState()
    }

    private fun showClosedState() {
        binding.layoutStateCode.visibility = View.GONE
        binding.layoutStateWaiting.visibility = View.GONE
        binding.layoutStateError.visibility = View.GONE
        binding.layoutStateClosed.visibility = View.VISIBLE
    }

    private fun validateAndNavigate() {
        lifecycleScope.launch {
            val result = repository.validateDeviceToken()
            result.fold(
                onSuccess = { isValid ->
                    if (isValid) {
                        navigateToPlayer()
                    } else {
                        setupPairing()
                    }
                },
                onFailure = {
                    setupPairing()
                }
            )
        }
    }

    private fun setupPairing() {
        showCodeState()
        binding.tvPairingCode.text = "······"
        binding.tvWaitingCode.text = "······"
        binding.tvInstructions.setText(R.string.pairing_connecting)
        attemptPair()
    }

    private fun attemptPair() {
        pairJob = lifecycleScope.launch {
            val result = repository.pairDevice()
            result.fold(
                onSuccess = { code ->
                    if (closed) return@fold
                    pairingCode = code
                    binding.tvPairingCode.text = formatCode(code)
                    binding.tvWaitingCode.text = plainCode(code)
                    binding.tvInstructions.setText(R.string.pairing_sub)
                    showCodeState()

                    startPolling()
                    scheduleWaitingState()
                },
                onFailure = { e ->
                    // State C: say it plainly and keep retrying from
                    // there; the screen only leaves C on success.
                    if (closed) return@fold
                    showErrorState(e.message)
                    delay(5000)
                    if (!isFinishing && !closed) attemptPair()
                }
            )
        }
    }

    /**
     * The mock separates the 6 digits with a middle dot: 482·913.
     * In the big code the dot is peach at 55% (a span); in the small
     * waiting-state reference it stays cream, as mocked.
     */
    private fun formatCode(code: String): CharSequence {
        if (code.length != 6) return code
        val spannable = SpannableString(plainCode(code))
        spannable.setSpan(
            ForegroundColorSpan(ContextCompat.getColor(this, R.color.embow_peach_55)),
            3, 4, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return spannable
    }

    private fun plainCode(code: String): String =
        if (code.length == 6) "${code.substring(0, 3)}·${code.substring(3)}" else code

    private fun showCodeState() {
        binding.layoutStateCode.visibility = View.VISIBLE
        binding.layoutStateWaiting.visibility = View.GONE
        binding.layoutStateError.visibility = View.GONE
        binding.layoutStateClosed.visibility = View.GONE
    }

    private fun showWaitingState() {
        if (pairingCode.isEmpty() || isFinishing || closed) return
        binding.layoutStateCode.visibility = View.GONE
        binding.layoutStateWaiting.visibility = View.VISIBLE
        binding.layoutStateError.visibility = View.GONE
        binding.layoutStateClosed.visibility = View.GONE
    }

    private fun showErrorState(detail: String?) {
        binding.layoutStateCode.visibility = View.GONE
        binding.layoutStateWaiting.visibility = View.GONE
        binding.layoutStateError.visibility = View.VISIBLE
        binding.layoutStateClosed.visibility = View.GONE
        binding.tvErrorDetail.text = detail?.take(140).orEmpty()
    }

    /**
     * The mock defines both states but no transition rule; the code
     * stays big for a 30-second reading window (long enough to type
     * six digits into the panel), then the screen settles into the
     * waiting state while polling continues.
     */
    private fun scheduleWaitingState() {
        waitingJob = lifecycleScope.launch {
            delay(WAITING_DELAY_MS)
            showWaitingState()
        }
    }

    private fun startPolling() {
        pollingJob = lifecycleScope.launch {
            while (isActive) {
                checkActivation()
                delay(3000)
            }
        }
    }

    private suspend fun checkActivation() {
        if (pairingCode.isEmpty()) return
        val result = repository.claimDeviceToken(pairingCode)
        result.fold(
            onSuccess = {
                if (closed) return@fold
                runOnUiThread {
                    Toast.makeText(this, "Device activated!", Toast.LENGTH_SHORT).show()
                    navigateToPlayer()
                }
            },
            onFailure = {
                // Includes the PENDING case: keep polling silently.
            }
        )
    }

    private fun navigateToPlayer() {
        val intent = Intent(this, MainActivity::class.java)
        startActivity(intent)
        finish()
    }

    private companion object {
        const val WAITING_DELAY_MS = 30_000L
    }
}
