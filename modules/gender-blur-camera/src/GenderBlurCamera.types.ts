import type { StyleProp, ViewStyle } from 'react-native';

export type CameraFacing = 'front' | 'back';
export type BlurTarget = 'female' | 'male' | 'all' | 'none';
export type BlurScope = 'full_body' | 'face_only';
export type BlurStyle = 'gaussian' | 'mosaic';
export type FlashMode = 'off' | 'on' | 'auto';

export interface TrackedSubject {
  id: number;
  gender: 'female' | 'male' | 'uncertain' | 'pending';
  confidence: number;
  isLocked: boolean;
  shouldBlur: boolean;
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface FacesDetectedEvent {
  count: number;
  femaleCount: number;
  maleCount: number;
  /** People currently covered by the live blur. */
  blurredCount: number;
  faces: TrackedSubject[];
}

/**
 * A captured photo. `uri` is the blurred copy; the clean original (`cleanUri`) and its data
 * (`metaUri`) stay in app-private storage so the editor can re-render it.
 */
export interface CapturedPhoto {
  uri: string;
  cleanUri: string;
  metaUri: string;
  width: number;
  height: number;
  femaleCount: number;
  maleCount: number;
  faceCount: number;
}

/**
 * A finished recording. The video is clean (unblurred) and lives in app-private storage;
 * render it with renderBlurredVideoAsync before showing or saving it.
 */
export interface RecordedVideo {
  videoUri: string;
  metaUri: string;
  durationMs?: number;
}

/**
 * A user's edit: force one person blurred or unblurred everywhere, keep a person sharp in front
 * of a blurred background ('focus'), or blur a spot the detector missed. Spot x and y are 0..1
 * across the media; r is a fraction of its width.
 */
export type BlurOverride =
  | { type: 'blur' | 'unblur' | 'focus'; subjectId: number }
  | { type: 'spot'; x: number; y: number; r: number };

/** Progress of the render started with that renderId, 0..1. */
export interface RenderProgressEvent {
  renderId: number;
  progress: number;
}

export interface RenderedMedia {
  uri: string;
  width: number;
  height: number;
}

/** @deprecated Use RenderedMedia. */
export type RenderedVideo = RenderedMedia;

export interface SubjectAtPoint {
  /** -1 means people whose face was never found (turned away or out of frame). */
  id: number;
  gender: 'female' | 'male' | 'uncertain' | 'pending' | 'unknown';
  /** Whether the current render blurs this person. */
  blurred: boolean;
}

/** Sent when a recording ends without stopRecordingAsync (app backgrounded, screen left). */
export type RecordingFinishedEvent = RecordedVideo | { error: string };

export interface GenderBlurCameraProps {
  style?: StyleProp<ViewStyle>;
  /** Runs the camera. Set false while another screen covers it, to free the camera. */
  active?: boolean;
  mode?: 'photo' | 'video';
  facing?: CameraFacing;
  flash?: FlashMode;
  blurTarget?: BlurTarget;
  blurScope?: BlurScope;
  blurStyle?: BlurStyle;
  blurRadius?: number; // 15 - 40, default 25
  confidenceThreshold?: number; // 0.50 - 0.95, default 0.65
  onFacesDetected?: (event: { nativeEvent: FacesDetectedEvent }) => void;
  onRecordingFinished?: (event: { nativeEvent: RecordingFinishedEvent }) => void;
}

export interface GenderBlurCameraRef {
  takePictureAsync: (options?: { quality?: number }) => Promise<CapturedPhoto>;
  startRecordingAsync: (options?: object) => Promise<void>;
  stopRecordingAsync: () => Promise<RecordedVideo>;
}
