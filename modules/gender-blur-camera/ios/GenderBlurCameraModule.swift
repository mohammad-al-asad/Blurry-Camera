import ExpoModulesCore

public class GenderBlurCameraModule: Module {
  public func definition() -> ModuleDefinition {
    Name("GenderBlurCamera")

    Function("isAvailable") {
      return true
    }

    View(GenderBlurCameraView.self) {
      Events("onFacesDetected")
      Events("onRecordingFinished")

      Prop("facing") { (view: GenderBlurCameraView, facing: String) in
        view.facing = facing
      }

      Prop("flash") { (view: GenderBlurCameraView, flash: String) in
        view.flash = flash
      }

      Prop("blurTarget") { (view: GenderBlurCameraView, target: String) in
        view.blurTarget = target
      }

      Prop("blurScope") { (view: GenderBlurCameraView, scope: String) in
        view.blurScope = scope
      }

      Prop("blurStyle") { (view: GenderBlurCameraView, style: String) in
        view.blurStyle = style
      }

      Prop("blurRadius") { (view: GenderBlurCameraView, radius: Int) in
        view.blurRadius = radius
      }

      Prop("confidenceThreshold") { (view: GenderBlurCameraView, threshold: Float) in
        view.confidenceThreshold = threshold
      }
    }
  }
}
