import React, { useState, useRef, useEffect } from 'react';
import {
  View,
  StyleSheet,
  StatusBar,
  Alert,
  Text,
  TouchableOpacity,
  Linking,
} from 'react-native';
import { useIsFocused, useRouter } from 'expo-router';
import { Ionicons } from '@expo/vector-icons';
import GenderBlurCameraView from '@/../modules/gender-blur-camera/src/GenderBlurCameraView';
import type {
  GenderBlurCameraRef,
  CameraFacing,
  FlashMode,
  BlurTarget,
  BlurScope,
  BlurStyle,
  FacesDetectedEvent,
  RecordedVideo,
  RecordingFinishedEvent,
} from '@/../modules/gender-blur-camera';
import CameraHeader from '@/components/CameraHeader';
import CameraBottomBar from '@/components/CameraBottomBar';
import SettingsSheet from '@/components/SettingsSheet';
import { ensureMicrophonePermission, useCameraPermissions } from '@/hooks/use-camera-permissions';
import { useLastSavedMedia } from '@/hooks/use-last-saved-media';

export default function CameraScreen() {
  const router = useRouter();
  const isFocused = useIsFocused();
  const permission = useCameraPermissions();
  const lastSaved = useLastSavedMedia();
  const cameraRef = useRef<GenderBlurCameraRef>(null);

  // Camera Settings State
  const [facing, setFacing] = useState<CameraFacing>('back');
  const [flash, setFlash] = useState<FlashMode>('off');
  const [blurTarget, setBlurTarget] = useState<BlurTarget>('female');
  const [blurScope, setBlurScope] = useState<BlurScope>('full_body');
  const [blurStyle, setBlurStyle] = useState<BlurStyle>('gaussian');
  const [blurRadius, setBlurRadius] = useState(25);
  const [confidenceThreshold, setConfidenceThreshold] = useState(0.65);

  // Live Detection State
  const [blurredCount, setBlurredCount] = useState(0);
  const [totalDetected, setTotalDetected] = useState(0);

  // Capture State
  const [cameraMode, setCameraMode] = useState<'photo' | 'video'>('photo');
  const [isRecording, setIsRecording] = useState(false);
  const [isCapturing, setIsCapturing] = useState(false);
  const [recordingSeconds, setRecordingSeconds] = useState(0);
  const [settingsVisible, setSettingsVisible] = useState(false);

  // The pending start, so a stop never runs before the recording has actually begun.
  const recordingStartRef = useRef<Promise<boolean> | null>(null);
  // The shutter's tap and long-press release can both fire; only one stop may run.
  const stoppingRef = useRef(false);

  useEffect(() => {
    if (!isRecording) return;
    setRecordingSeconds(0);
    const timer = setInterval(() => setRecordingSeconds((prev) => prev + 1), 1000);
    return () => clearInterval(timer);
  }, [isRecording]);

  const handleToggleFlash = () => {
    setFlash((prev) => (prev === 'off' ? 'on' : prev === 'on' ? 'auto' : 'off'));
  };

  const handleFlipCamera = () => {
    if (isRecording) return;
    setFacing((prev) => (prev === 'front' ? 'back' : 'front'));
  };

  const handleChangeMode = (mode: 'photo' | 'video') => {
    if (isRecording) return;
    setCameraMode(mode);
    if (mode === 'video') ensureMicrophonePermission().catch(() => {});
  };

  const handleFacesDetected = (event: { nativeEvent: FacesDetectedEvent }) => {
    const { blurredCount: blurred, count } = event.nativeEvent;
    setBlurredCount(blurred);
    setTotalDetected(count);
  };

  const openVideoReview = (result: RecordedVideo) => {
    router.push({
      pathname: '/review',
      params: {
        kind: 'video',
        mediaUri: result.videoUri,
        metaUri: result.metaUri,
        blurStyle,
        blurScope,
        blurRadius: String(blurRadius),
      },
    });
  };

  // Photo Capture: the native side returns a blurred copy plus what it needs to re-render.
  const handleTakePhoto = async () => {
    if (!cameraRef.current || isCapturing) return;
    setIsCapturing(true);
    try {
      const photo = await cameraRef.current.takePictureAsync();
      router.push({
        pathname: '/review',
        params: {
          kind: 'photo',
          mediaUri: photo.cleanUri,
          metaUri: photo.metaUri,
          renderedUri: photo.uri,
          width: String(photo.width),
          height: String(photo.height),
          blurStyle,
          blurScope,
          blurRadius: String(blurRadius),
        },
      });
    } catch (e: any) {
      Alert.alert('Photo Not Saved', e?.message ?? 'The photo could not be processed.');
    } finally {
      setIsCapturing(false);
    }
  };

  const handleStartRecording = () => {
    if (!cameraRef.current || recordingStartRef.current) return;
    setIsRecording(true);
    recordingStartRef.current = cameraRef.current.startRecordingAsync().then(
      () => true,
      (e: any) => {
        recordingStartRef.current = null;
        setIsRecording(false);
        Alert.alert('Recording Error', e?.message ?? 'The recording could not start.');
        return false;
      }
    );
  };

  const handleStopRecording = async () => {
    const started = recordingStartRef.current;
    if (!cameraRef.current || !started || stoppingRef.current) return;
    stoppingRef.current = true;
    setIsRecording(false);
    try {
      if (!(await started)) return;
      // The recording is clean (unblurred) and private; the editor renders the blur.
      const result = await cameraRef.current.stopRecordingAsync();
      openVideoReview(result);
    } catch (e: any) {
      Alert.alert('Recording Failed', e?.message ?? 'The video could not be saved.');
    } finally {
      recordingStartRef.current = null;
      stoppingRef.current = false;
    }
  };

  // A recording that ended without the stop button (e.g. the app went to the background).
  const handleRecordingFinished = (event: { nativeEvent: RecordingFinishedEvent }) => {
    recordingStartRef.current = null;
    setIsRecording(false);
    const result = event.nativeEvent;
    if ('error' in result) {
      Alert.alert('Recording Stopped', result.error);
    } else {
      openVideoReview(result);
    }
  };

  const handleShutterPress = () => {
    if (cameraMode === 'photo') {
      handleTakePhoto();
    } else if (isRecording) {
      handleStopRecording();
    } else {
      handleStartRecording();
    }
  };

  const handleGalleryPress = () => {
    if (!lastSaved) {
      Alert.alert('Gallery', 'Nothing saved yet. Saved photos and videos go to your Camera folder.');
      return;
    }
    Linking.openURL(lastSaved.uri).catch(() =>
      Alert.alert('Gallery', 'Open your Gallery app to see the saved file in the Camera folder.')
    );
  };

  if (permission.state !== 'granted') {
    return (
      <View style={[styles.container, styles.centered]}>
        <StatusBar barStyle="light-content" translucent backgroundColor="transparent" />
        {permission.state !== 'checking' && (
          <View style={styles.permissionCard}>
            <Ionicons name="camera-outline" size={44} color="#38BDF8" />
            <Text style={styles.permissionTitle}>Camera access needed</Text>
            <Text style={styles.permissionText}>
              The camera finds people and blurs them on this device. Nothing is uploaded.
            </Text>
            <TouchableOpacity
              style={styles.permissionButton}
              onPress={permission.state === 'blocked' ? permission.openSettings : permission.request}>
              <Text style={styles.permissionButtonText}>
                {permission.state === 'blocked' ? 'Open Settings' : 'Allow Camera'}
              </Text>
            </TouchableOpacity>
          </View>
        )}
      </View>
    );
  }

  return (
    <View style={styles.container}>
      <StatusBar barStyle="light-content" translucent backgroundColor="transparent" />

      {/* Fullscreen native camera with live detection and blur. Paused under the editor. */}
      <GenderBlurCameraView
        ref={cameraRef}
        style={StyleSheet.absoluteFill}
        active={isFocused}
        mode={cameraMode}
        facing={facing}
        flash={flash}
        blurTarget={blurTarget}
        blurScope={blurScope}
        blurStyle={blurStyle}
        blurRadius={blurRadius}
        confidenceThreshold={confidenceThreshold}
        onFacesDetected={handleFacesDetected}
        onRecordingFinished={handleRecordingFinished}
      />

      <CameraHeader
        flash={flash}
        onToggleFlash={handleToggleFlash}
        onOpenSettings={() => setSettingsVisible(true)}
        blurredCount={blurredCount}
        totalFaces={totalDetected}
        isRecording={isRecording}
        recordingSeconds={recordingSeconds}
      />

      <CameraBottomBar
        onCapturePress={handleShutterPress}
        onCaptureLongPressStart={() => {
          if (!isRecording && !isCapturing) {
            setCameraMode('video');
            handleStartRecording();
          }
        }}
        onCaptureLongPressEnd={() => {
          if (isRecording) handleStopRecording();
        }}
        onFlipPress={handleFlipCamera}
        onGalleryPress={handleGalleryPress}
        lastMedia={lastSaved}
        isRecording={isRecording}
        isBusy={isCapturing}
        cameraMode={cameraMode}
        onChangeMode={handleChangeMode}
      />

      <SettingsSheet
        visible={settingsVisible}
        onClose={() => setSettingsVisible(false)}
        blurTarget={blurTarget}
        onChangeTarget={setBlurTarget}
        blurScope={blurScope}
        onChangeScope={setBlurScope}
        blurStyle={blurStyle}
        onChangeStyle={setBlurStyle}
        blurRadius={blurRadius}
        onChangeRadius={setBlurRadius}
        confidenceThreshold={confidenceThreshold}
        onChangeThreshold={setConfidenceThreshold}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: '#000000',
  },
  centered: {
    alignItems: 'center',
    justifyContent: 'center',
    padding: 24,
  },
  permissionCard: {
    alignItems: 'center',
    gap: 12,
    maxWidth: 320,
  },
  permissionTitle: {
    color: '#FFFFFF',
    fontSize: 20,
    fontWeight: '700',
  },
  permissionText: {
    color: '#94A3B8',
    fontSize: 14,
    textAlign: 'center',
    lineHeight: 20,
  },
  permissionButton: {
    marginTop: 8,
    paddingHorizontal: 22,
    paddingVertical: 12,
    borderRadius: 16,
    backgroundColor: '#0EA5E9',
  },
  permissionButtonText: {
    color: '#FFFFFF',
    fontSize: 15,
    fontWeight: '700',
  },
});
