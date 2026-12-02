import ExpoModulesCore
import UIKit
import AVFoundation

public class GenderBlurCameraView: ExpoView {
  public let onFacesDetected = EventDispatcher()
  public let onRecordingFinished = EventDispatcher()

  public var facing: String = "back"
  public var flash: String = "off"
  public var blurTarget: String = "female"
  public var blurScope: String = "full_body"
  public var blurRadius: Int = 25
  public var blurStyle: String = "blur"
  public var confidenceThreshold: Float = 0.60

  private let previewLayer = AVCaptureVideoPreviewLayer()

  public required init(appContext: AppContext? = nil) {
    super.init(appContext: appContext)
    backgroundColor = .black
    layer.addSublayer(previewLayer)
  }

  public override func layoutSubviews() {
    super.layoutSubviews()
    previewLayer.frame = bounds
  }
}
