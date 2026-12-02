import React, { forwardRef, useImperativeHandle, useRef } from 'react';
import { requireNativeViewManager } from 'expo-modules-core';
import { findNodeHandle } from 'react-native';
import type {
  GenderBlurCameraProps,
  GenderBlurCameraRef,
  CapturedPhoto,
  RecordedVideo,
} from './GenderBlurCamera.types';
import GenderBlurCameraModule from './GenderBlurCameraModule';

const NativeView = requireNativeViewManager('GenderBlurCamera');

export const GenderBlurCameraView = forwardRef<GenderBlurCameraRef, GenderBlurCameraProps>(
  (
    {
      active = true,
      mode = 'photo',
      facing = 'back',
      flash = 'off',
      blurTarget = 'female',
      blurScope = 'full_body',
      blurStyle = 'gaussian',
      blurRadius = 25,
      confidenceThreshold = 0.65,
      style,
      onFacesDetected,
      onRecordingFinished,
      ...restProps
    },
    ref
  ) => {
    const nativeRef = useRef<any>(null);

    const viewTag = () => {
      const tag = findNodeHandle(nativeRef.current);
      if (!tag) throw new Error('Camera view handle not found');
      return tag;
    };

    useImperativeHandle(ref, () => ({
      takePictureAsync: (options = {}): Promise<CapturedPhoto> =>
        GenderBlurCameraModule.takePictureAsync(viewTag(), options),
      startRecordingAsync: (options = {}): Promise<void> =>
        GenderBlurCameraModule.startRecordingAsync(viewTag(), options),
      stopRecordingAsync: (): Promise<RecordedVideo> =>
        GenderBlurCameraModule.stopRecordingAsync(viewTag()),
    }));

    return (
      <NativeView
        ref={nativeRef}
        style={style}
        active={active}
        mode={mode}
        facing={facing}
        flash={flash}
        blurTarget={blurTarget}
        blurScope={blurScope}
        blurStyle={blurStyle}
        blurRadius={blurRadius}
        confidenceThreshold={confidenceThreshold}
        onFacesDetected={onFacesDetected}
        onRecordingFinished={onRecordingFinished}
        {...restProps}
      />
    );
  }
);

GenderBlurCameraView.displayName = 'GenderBlurCameraView';
export default GenderBlurCameraView;
