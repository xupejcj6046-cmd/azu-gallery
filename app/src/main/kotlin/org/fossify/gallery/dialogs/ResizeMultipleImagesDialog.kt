package org.fossify.gallery.dialogs

import android.graphics.Point
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.databinding.DialogResizeMultipleImagesBinding
import org.fossify.gallery.extensions.ensureWriteAccess
import org.fossify.gallery.extensions.rescanPathsAndUpdateLastModified
import org.fossify.gallery.extensions.resizeImage
import java.io.File
import kotlin.math.roundToInt

private const val DEFAULT_RESIZE_FACTOR = "75"

class ResizeMultipleImagesDialog(
    private val activity: BaseSimpleActivity,
    private val imagePaths: List<String>,
    private val imageSizes: List<Point>,
    private val callback: () -> Unit
) {

    private var dialog: AlertDialog? = null
    private val binding = DialogResizeMultipleImagesBinding.inflate(activity.layoutInflater)
    private val progressView = binding.resizeProgress
    private val resizeFactorEditText = binding.resizeFactorEditText

    init {
        resizeFactorEditText.setText(DEFAULT_RESIZE_FACTOR)
        progressView.apply {
            max = imagePaths.size
            setIndicatorColor(activity.getProperPrimaryColor())
        }

        activity.getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this, R.string.resize_multiple_images) { alertDialog ->
                    dialog = alertDialog
                    alertDialog.showKeyboard(resizeFactorEditText)

                    val positiveButton = alertDialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    val negativeButton = alertDialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                    positiveButton.setOnClickListener {
                        val resizeFactorText = resizeFactorEditText.text?.toString()
                        if (resizeFactorText.isNullOrEmpty() || resizeFactorText.toInt() !in 10..90) {
                            activity.toast(R.string.resize_factor_error)
                            return@setOnClickListener
                        }

                        val resizeFactor = resizeFactorText.toFloat().div(100)

                        alertDialog.setCanceledOnTouchOutside(false)
                        azuInputs = arrayOf(binding.resizeFactorInputLayout, positiveButton, negativeButton)
                        azuInputs.forEach {
                            it.isEnabled = false
                            it.alpha = 0.6f
                        }
                        resizeImages(resizeFactor)
                    }
                }
            }
    }

    private var azuInputs: Array<android.view.View> = emptyArray()

    /** 授權被拒絕：進度收起來、按鈕恢復（可以重按或取消） */
    private fun azuEnableInputs() {
        progressView.hide()
        dialog?.setCanceledOnTouchOutside(true)
        azuInputs.forEach {
            it.isEnabled = true
            it.alpha = 1f
        }
    }

    private fun resizeImages(factor: Float) {
        progressView.show()
        with(activity) {
            val newSizes = imageSizes.map {
                val width = (it.x * factor).roundToInt()
                val height = (it.y * factor).roundToInt()
                Point(width, height)
            }

            val parentPath = imagePaths.first().getParentPath()
            val pathsToRescan = arrayListOf<String>()
            val stamps = mutableMapOf<String, org.fossify.gallery.azu.AzuSafeWrite.Stamp>()

            // azu27 第六輪（Codex 第 15 項）：授權被拒絕也要回來（原本不回呼，對話框一直停在進度）：恢復按鈕讓使用者重選或取消
            ensureWriteAccess(parentPath, onDenied = { runOnUiThread { azuEnableInputs() } }) {
                ensureBackgroundThread {
                    // azu27 第十七輪（Codex 抽查第十六輪 B2）：待確認的另外數，不算進失敗張數（原本算失敗，使用者會以為沒存、再縮一次）
                    var pendingCount = 0
                    // azu27 第十八輪（Codex 抽查第十七輪 B）：最後要說是哪幾張（幾張、第一張的檔名）
                    var firstPending: String? = null
                    for (i in imagePaths.indices) {
                        val path = imagePaths[i]
                        val size = newSizes[i]
                        // 原地縮小：內容換過，修改時間是寫入前的再加 1 秒（Google 相簿才會換新圖，見 AzuMediaDates.afterContentChange）。
                        // azu27 第五輪（Codex 第 10 項）：由 AzuSafeWrite 在寫入鎖裡讀、算、改，[stamp] 記下實際用的（原本在這裡先讀時間）
                        val stamp = org.fossify.gallery.azu.AzuSafeWrite.Stamp()
                        // azu27 第六輪（Codex 第 15 項）：一張一張等真正的結果（直接寫的那條要先問授權、在背景寫完才回來；
                        // 原本不等，先算失敗數、先掃描，晚到的結果還會改到清單）。授權框開著可能等很久，所以不設時限。
                        // azu27 第七輪（Codex 第 28 項）：原本每張一個 CountDownLatch、await() 沒有結束條件——回呼裡丟例外就數不到，
                        // 畫面關掉了結果不來也永遠等下去。改用 AzuOneResult：結果只算一次、丟例外也算完成；畫面已經關掉還沒有結果
                        // 就整批停（不開始下一張）；不等了之後才到的成功結果，那一張自己補掃描、補時間
                        val one = org.fossify.gallery.azu.AzuOneResult<Boolean>(
                            onResult = { ok ->
                                if (ok) {
                                    synchronized(pathsToRescan) {
                                        pathsToRescan.add(path)
                                        stamps[path] = stamp
                                    }
                                    runOnUiThread {
                                        progressView.progress = i + 1
                                    }
                                }
                            },
                            onLate = { ok -> if (ok) rescanPathsAndUpdateLastModified(arrayListOf(path), mapOf(path to stamp)) {} },
                        )
                        try {
                            resizeImage(path, path, size, quiet = true, stamp = stamp) { one.finish(it) }
                        } catch (e: OutOfMemoryError) {
                            toast(org.fossify.commons.R.string.out_of_memory_error)
                            one.finish(false)
                        } catch (e: Exception) {
                            showErrorToast(e)
                            one.finish(false)
                        }
                        if (!one.await(gone = { isDestroyed || isFinishing })) break
                        if (stamp.pending) pendingCount++
                        if (stamp.pending && firstPending == null) firstPending = java.io.File(path).name
                        // 寫入授權被拒絕（或問不出來）：後面每一張也會一樣，整批停，不再一張一張問
                        if (stamp.direct?.why == org.fossify.gallery.azu.AzuSafeWrite.Why.DENIED) break
                    }

                    val failureCount = imagePaths.size - pathsToRescan.size - pendingCount
                    // 修改時間沒改成的（記憶卡這類不讓改）照實說（azu27 第六輪 Codex 第 9 項）
                    val timeNotKept = stamps.values.count { it.time > 0L && !it.applied }
                    if (failureCount > 0) {
                        toast(resources.getQuantityString(R.plurals.failed_to_resize_images, failureCount, failureCount))
                    } else if (timeNotKept > 0) {
                        toast(getString(R.string.azu_resized_time_not_kept, timeNotKept), android.widget.Toast.LENGTH_LONG)
                    } else if (pendingCount == 0) {
                        toast(R.string.images_resized_successfully)
                    }
                    if (pendingCount > 0) toast(getString(R.string.azu_resize_pending_some, pendingCount, firstPending ?: ""), android.widget.Toast.LENGTH_LONG)

                    rescanPathsAndUpdateLastModified(pathsToRescan, stamps) {
                        activity.runOnUiThread {
                            // 畫面可能已經關掉了（對話框跟著沒了）
                            try {
                                dialog?.dismiss()
                            } catch (ignored: Exception) {
                            }
                            callback.invoke()
                        }
                    }
                }
            }
        }
    }
}
