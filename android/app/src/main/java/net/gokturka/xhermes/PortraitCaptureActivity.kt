package net.gokturka.xhermes

import com.journeyapps.barcodescanner.CaptureActivity

/**
 * Portrait-locked ZXing QR CaptureActivity so the scanner opens vertically
 * instead of ZXing's default sensorLandscape orientation.
 */
class PortraitCaptureActivity : CaptureActivity()
