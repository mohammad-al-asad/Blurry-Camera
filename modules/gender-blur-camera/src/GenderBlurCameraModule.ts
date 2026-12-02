import { NativeModule, requireNativeModule } from 'expo-modules-core';

import type {
  BlurOverride,
  BlurScope,
  BlurStyle,
  CapturedPhoto,
  RecordedVideo,
  RenderProgressEvent,
  RenderedMedia,
  SubjectAtPoint,
} from './GenderBlurCamera.types';

interface RenderOptions {
  metaUri: string;
  overrides: BlurOverride[];
  blurStyle: BlurStyle;
  /** 1 is the default strength; the camera's Light/Medium/Heavy setting is radius / 25. */
  blurStrength?: number;
  /** Face or whole body; defaults to the cover the capture was made with. */
  blurScope?: BlurScope;
  /** Echoed in onRenderProgress events, to tell renders apart. */
  renderId?: number;
}

type GenderBlurCameraEvents = {
  /** Progress of a render, 0..1, for the renderId it was started with. */
  onRenderProgress: (event: RenderProgressEvent) => void;
};

declare class GenderBlurCameraNativeModule extends NativeModule<GenderBlurCameraEvents> {
  isAvailable(): boolean;
  takePictureAsync(viewTag: number, options: object): Promise<CapturedPhoto>;
  startRecordingAsync(viewTag: number, options: object): Promise<void>;
  /** Resolves once the video file and its data are complete. */
  stopRecordingAsync(viewTag: number): Promise<RecordedVideo>;
  saveToCameraFolderAsync(fileUri: string): Promise<{ success: boolean; galleryUri: string }>;
  /** Renders a clean recording into a new video with the privacy blur applied. */
  renderBlurredVideoAsync(options: RenderOptions & { videoUri: string }): Promise<RenderedMedia>;
  /** Renders a clean photo into a new JPEG with the privacy blur applied. */
  renderBlurredPhotoAsync(options: RenderOptions & { photoUri: string }): Promise<RenderedMedia>;
  /**
   * Finds the person at a point of a clean photo or recording. x and y are 0..1 across the
   * upright media; timeMs is ignored for photos.
   */
  findSubjectAtAsync(options: {
    mediaUri: string;
    metaUri: string;
    timeMs: number;
    x: number;
    y: number;
    overrides: BlurOverride[];
    /** With face-only cover, only taps on a head find someone. */
    blurScope?: BlurScope;
  }): Promise<SubjectAtPoint | null>;
  /** Deletes app-cache files (clean captures, sidecars, renders). Other paths are ignored. */
  deleteFilesAsync(uris: string[]): Promise<void>;
}

export default requireNativeModule<GenderBlurCameraNativeModule>('GenderBlurCamera');
