@file:OptIn(ExperimentalForeignApi::class)

package opd.phone

import android.view.View
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureMetadataOutput
import platform.AVFoundation.AVCaptureMetadataOutputObjectsDelegateProtocol
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVMetadataMachineReadableCodeObject
import platform.AVFoundation.AVMetadataObjectTypeQRCode
import platform.AVFoundation.authorizationStatusForMediaType
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

val cameraAllowed: Boolean get() = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo) == AVAuthorizationStatusAuthorized

/** iOS asks once; after a no only its settings can change that. */
val cameraRefused: Boolean get() = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo).let { it == AVAuthorizationStatusDenied || it == AVAuthorizationStatusRestricted }

fun openAppSettings() {
    UIApplication.sharedApplication.openURL(NSURL(string = UIApplicationOpenSettingsURLString), emptyMap<Any?, Any>(), null)
}

/** The camera's picture. [onText] gets what each new QR code in it says, on the main thread. */
class QrCamera(private val onText: (String) -> Unit, private val onFailed: () -> Unit) : View() {
    private val session = AVCaptureSession()
    private val queue = dispatch_queue_create("opd.camera", null)
    private val reader = Reader { if (it != last) onText(it.also { last = it }) }
    private var last: String? = null

    override val native: UIView = object : UIView(CGRectMake(0.0, 0.0, 0.0, 0.0)) {
        private val picture = AVCaptureVideoPreviewLayer(session = session).also {
            it.videoGravity = AVLayerVideoGravityResizeAspectFill
            layer.addSublayer(it)
        }

        override fun layoutSubviews() {
            super.layoutSubviews()
            picture.setFrame(bounds)
        }
    }

    fun start() {
        val device = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)
        val input = device?.let { AVCaptureDeviceInput.deviceInputWithDevice(it, null) }
        val output = AVCaptureMetadataOutput()
        if (input == null || !session.canAddInput(input) || !session.canAddOutput(output)) return onMain(onFailed)
        session.addInput(input)
        session.addOutput(output)
        output.setMetadataObjectsDelegate(reader, dispatch_get_main_queue())
        output.metadataObjectTypes = listOf(AVMetadataObjectTypeQRCode)
        dispatch_async(queue) { session.startRunning() }
    }

    fun stop() = dispatch_async(queue) { session.stopRunning() }

    private class Reader(private val found: (String) -> Unit) : NSObject(), AVCaptureMetadataOutputObjectsDelegateProtocol {
        override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
            didOutputMetadataObjects.firstNotNullOfOrNull { (it as? AVMetadataMachineReadableCodeObject)?.stringValue }?.let(found)
        }
    }
}
