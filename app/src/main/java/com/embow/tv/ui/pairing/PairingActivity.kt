package com.embow.tv.ui.pairing

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.embow.tv.BuildConfig
import com.embow.tv.data.network.ApiClient
import com.embow.tv.data.repository.EmbowRepository
import com.embow.tv.data.storage.SecureStorage
import com.embow.tv.databinding.ActivityPairingBinding
import com.embow.tv.ui.player.MainActivity
import com.embow.tv.util.QRCodeGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * F2 · Pairing.
 *
 * The pairing code is minted by the SERVER (pair-device) and only
 * then displayed. The previous version invented a random code
 * locally, so the code on screen could never match the one the
 * venue enters in the panel and activation was impossible.
 */
class PairingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPairingBinding
    private lateinit var repository: EmbowRepository
    private var pairingCode: String = ""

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

        if (repository.isDeviceActivated()) {
            validateAndNavigate()
            return
        }

        setupPairing()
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
        val deviceId = repository.getDeviceId()
        binding.tvDeviceId.text = "Device ID: $deviceId"
        binding.tvPairingCode.text = "······"
        binding.tvInstructions.text = "Conectando con EMBOW para obtener tu código…"

        lifecycleScope.launch {
            val result = repository.pairDevice()
            result.fold(
                onSuccess = { code ->
                    pairingCode = code
                    binding.tvPairingCode.text = pairingCode

                    val qrContent = "embow://pair?code=$pairingCode&device=$deviceId"
                    val qrBitmap = QRCodeGenerator.generateQRCode(qrContent, 400)
                    binding.ivQrCode.setImageBitmap(qrBitmap)

                    binding.tvInstructions.text =
                        "1. Entra al panel de tu venue en EMBOW\n" +
                        "2. Ve a Pantallas → Agregar pantalla\n" +
                        "3. Ingresa el código: $pairingCode\n" +
                        "4. Espera la activación…"

                    startPolling()
                },
                onFailure = { e ->
                    binding.tvInstructions.text =
                        "No se pudo obtener el código de emparejamiento (${e.message}). Reintentando…"
                    delay(5000)
                    if (!isFinishing) setupPairing()
                }
            )
        }
    }

    private fun startPolling() {
        lifecycleScope.launch {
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
}
