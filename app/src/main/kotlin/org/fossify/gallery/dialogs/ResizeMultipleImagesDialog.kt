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
                    for (i in imagePaths.indices) {
                        val path = imagePaths[i]
                        val size = newSizes[i]
                        // 原地縮小：內容換過，修改時間是寫入前的再加 1 秒（Google 相簿才會換新圖，見 AzuMediaDates.afterContentChange）。
                        // azu27 第五輪（Codex 第 10 項）：由 AzuSafeWrite 在寫入鎖裡讀、算、改，[stamp] 記下實際用的（原本在這裡先讀時間）
                        val stamp = org.fossify.gallery.azu.AzuSafeWrite.Stamp()
                        // azu27 第六輪（Codex 第 15 項）：一張一張等真正的結果（直接寫的那條要先問授權、在背景寫完才回來；
                        // 原本不等，先算失敗數、先掃描，晚到的結果還會改到清單）。授權框開著可能等很久，所以不設時限
                        val finished = java.util.concurrent.CountDownLatch(1)
                        try {
                            resizeImage(path, path, size, quiet = true, stamp = stamp) {
                                if (it) {
                                    synchronized(pathsToRescan) {
                                        pathsToRescan.add(path)
                                        stamps[path] = stamp
                                    }
                                    runOnUiThread {
                                        progressView.progress = i + 1
                                    }
                                }
                                finished.countDown()
                            }
                        } catch (e: OutOfMemoryError) {
                            toast(org.fossify.commons.R.string.out_of_memory_error)
                            finished.countDown()
                        } catch (e: Exception) {
                            showErrorToast(e)
                            finished.countDown()
                        }
                        finished.await()
                    }

                    val failureCount = imagePaths.size - pathsToRescan.size
                    // 修改時間沒改成的（記憶卡這類不讓改）照實說（azu27 第六輪 Codex 第 9 項）
                    val timeNotKept = stamps.values.count { it.time > 0L && !it.applied }
                    if (failureCount > 0) {
                        toast(resources.getQuantityString(R.plurals.failed_to_resize_images, failureCount, failureCount))
                    } else if (timeNotKept > 0) {
                        toast(getString(R.string.azu_resized_time_not_kept, timeNotKept), android.widget.Toast.LENGTH_LONG)
                    } else {
                        toast(R.string.images_resized_successfully)
                    }

                    rescanPathsAndUpdateLastModified(pathsToRescan, stamps) {
                        activity.runOnUiThread {
                            dialog?.dismiss()
                            callback.invoke()
                        }
                    }
                }
            }
        }
    }
}
