import React from 'react';
import {
  View,
  StyleSheet,
  TouchableOpacity,
  Image,
  Text,
  ActivityIndicator,
} from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { SavedMedia } from '@/hooks/use-last-saved-media';

interface CameraBottomBarProps {
  onCapturePress: () => void;
  onCaptureLongPressStart: () => void;
  onCaptureLongPressEnd: () => void;
  onFlipPress: () => void;
  onGalleryPress: () => void;
  lastMedia?: SavedMedia | null;
  isRecording: boolean;
  /** A photo is being processed; the shutter waits. */
  isBusy?: boolean;
  cameraMode: 'photo' | 'video';
  onChangeMode: (mode: 'photo' | 'video') => void;
}

export const CameraBottomBar: React.FC<CameraBottomBarProps> = ({
  onCapturePress,
  onCaptureLongPressStart,
  onCaptureLongPressEnd,
  onFlipPress,
  onGalleryPress,
  lastMedia,
  isRecording,
  isBusy = false,
  cameraMode,
  onChangeMode,
}) => {
  const insets = useSafeAreaInsets();

  return (
    <View style={[styles.bottomWrapper, { paddingBottom: Math.max(insets.bottom, 24) }]}>
      {/* Mode Selector Tabs */}
      <View style={styles.modeTabs}>
        <TouchableOpacity
          onPress={() => onChangeMode('photo')}
          activeOpacity={0.7}
          style={styles.modeTab}>
          <Text style={[styles.modeText, cameraMode === 'photo' && styles.activeModeText]}>
            PHOTO
          </Text>
          {cameraMode === 'photo' && <View style={styles.activeModeDot} />}
        </TouchableOpacity>

        <TouchableOpacity
          onPress={() => onChangeMode('video')}
          activeOpacity={0.7}
          style={styles.modeTab}>
          <Text style={[styles.modeText, cameraMode === 'video' && styles.activeModeText]}>
            VIDEO
          </Text>
          {cameraMode === 'video' && <View style={styles.activeModeDot} />}
        </TouchableOpacity>
      </View>

      {/* Frosted Glass Capsule Pill (Exact match to reference photo) */}
      <View style={styles.frostedCapsule}>
        {/* Left: Gallery Thumbnail Preview Button */}
        <TouchableOpacity
          style={styles.thumbnailButton}
          onPress={onGalleryPress}
          activeOpacity={0.75}
          accessibilityLabel="Open Gallery">
          {lastMedia?.kind === 'photo' ? (
            <Image source={{ uri: lastMedia.uri }} style={styles.thumbnailImage} />
          ) : lastMedia?.kind === 'video' ? (
            <View style={styles.thumbnailPlaceholder}>
              <Ionicons name="videocam" size={22} color="#FFFFFF" />
            </View>
          ) : (
            <View style={styles.thumbnailPlaceholder}>
              <Ionicons name="images-outline" size={24} color="#FFFFFF" />
            </View>
          )}
        </TouchableOpacity>

        {/* Center: Iconic Dual-Ring White Shutter / Record Button */}
        <TouchableOpacity
          style={styles.outerShutterRing}
          onPress={onCapturePress}
          onLongPress={onCaptureLongPressStart}
          onPressOut={onCaptureLongPressEnd}
          delayLongPress={250}
          disabled={isBusy}
          activeOpacity={0.85}
          accessibilityLabel={isRecording ? 'Stop Recording' : 'Take Photo or Record'}>
          {isBusy ? (
            <ActivityIndicator size="large" color="#FFFFFF" />
          ) : (
            <View
              style={[
                styles.innerShutterCircle,
                isRecording && styles.innerRecordingSquare,
                cameraMode === 'video' && !isRecording && styles.videoModeShutter,
              ]}
            />
          )}
        </TouchableOpacity>

        {/* Right: Circular Camera Flip Button */}
        <TouchableOpacity
          style={styles.flipButton}
          onPress={onFlipPress}
          activeOpacity={0.75}
          accessibilityLabel="Flip Camera">
          <Ionicons name="camera-reverse-outline" size={26} color="#FFFFFF" />
        </TouchableOpacity>
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  bottomWrapper: {
    position: 'absolute',
    bottom: 0,
    left: 0,
    right: 0,
    alignItems: 'center',
    zIndex: 20,
  },
  modeTabs: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 24,
    marginBottom: 14,
    backgroundColor: 'rgba(0, 0, 0, 0.40)',
    paddingHorizontal: 16,
    paddingVertical: 5,
    borderRadius: 16,
  },
  modeTab: {
    alignItems: 'center',
    paddingHorizontal: 4,
  },
  modeText: {
    color: 'rgba(255, 255, 255, 0.60)',
    fontSize: 12,
    fontWeight: '700',
    letterSpacing: 1,
  },
  activeModeText: {
    color: '#FACC15', // Amber gold accent
  },
  activeModeDot: {
    width: 4,
    height: 4,
    borderRadius: 2,
    backgroundColor: '#FACC15',
    marginTop: 3,
  },
  frostedCapsule: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    width: '88%',
    maxWidth: 380,
    height: 94,
    borderRadius: 47,
    backgroundColor: 'rgba(255, 255, 255, 0.22)',
    borderWidth: 1.5,
    borderColor: 'rgba(255, 255, 255, 0.35)',
    paddingHorizontal: 18,
    shadowColor: '#000000',
    shadowOffset: { width: 0, height: 8 },
    shadowOpacity: 0.35,
    shadowRadius: 16,
    elevation: 8,
  },
  thumbnailButton: {
    width: 52,
    height: 52,
    borderRadius: 26,
    overflow: 'hidden',
    borderWidth: 2,
    borderColor: 'rgba(255, 255, 255, 0.50)',
    backgroundColor: 'rgba(0, 0, 0, 0.35)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  thumbnailImage: {
    width: '100%',
    height: '100%',
  },
  thumbnailPlaceholder: {
    width: '100%',
    height: '100%',
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: 'rgba(255, 255, 255, 0.15)',
  },
  outerShutterRing: {
    width: 76,
    height: 76,
    borderRadius: 38,
    borderWidth: 4,
    borderColor: '#FFFFFF',
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: 'transparent',
    shadowColor: '#000000',
    shadowOffset: { width: 0, height: 2 },
    shadowOpacity: 0.25,
    shadowRadius: 6,
  },
  innerShutterCircle: {
    width: 60,
    height: 60,
    borderRadius: 30,
    backgroundColor: '#FFFFFF',
  },
  videoModeShutter: {
    backgroundColor: '#EF4444', // Red center for video mode
  },
  innerRecordingSquare: {
    width: 32,
    height: 32,
    borderRadius: 8,
    backgroundColor: '#EF4444',
  },
  flipButton: {
    width: 52,
    height: 52,
    borderRadius: 26,
    backgroundColor: 'rgba(255, 255, 255, 0.20)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.35)',
    alignItems: 'center',
    justifyContent: 'center',
  },
});

export default CameraBottomBar;
