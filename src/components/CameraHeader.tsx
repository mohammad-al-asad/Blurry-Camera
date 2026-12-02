import React from 'react';
import { View, StyleSheet, TouchableOpacity, Text } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { FlashMode } from '@/../modules/gender-blur-camera';

interface CameraHeaderProps {
  flash: FlashMode;
  onToggleFlash: () => void;
  onOpenSettings: () => void;
  /** People the live blur currently covers. */
  blurredCount: number;
  totalFaces: number;
  isRecording: boolean;
  recordingSeconds: number;
}

export const CameraHeader: React.FC<CameraHeaderProps> = ({
  flash,
  onToggleFlash,
  onOpenSettings,
  blurredCount,
  totalFaces,
  isRecording,
  recordingSeconds,
}) => {
  const insets = useSafeAreaInsets();

  const getFlashIcon = () => {
    switch (flash) {
      case 'on':
        return 'flash';
      case 'auto':
        return 'flash-outline';
      default:
        return 'flash-off';
    }
  };

  const formatRecordingTime = (secs: number) => {
    const m = Math.floor(secs / 60)
      .toString()
      .padStart(2, '0');
    const s = (secs % 60).toString().padStart(2, '0');
    return `${m}:${s}`;
  };

  return (
    <View style={[styles.headerContainer, { paddingTop: Math.max(insets.top, 16) }]}>
      {/* Left: Circular Frosted Glass Flash Button */}
      <TouchableOpacity
        style={styles.circularGlassButton}
        onPress={onToggleFlash}
        activeOpacity={0.7}
        accessibilityLabel="Toggle Flash">
        <Ionicons name={getFlashIcon()} size={22} color="#FFFFFF" />
      </TouchableOpacity>

      {/* Center: Live Status Badge / Recording Timer */}
      {isRecording ? (
        <View style={styles.recordingPill}>
          <View style={styles.redRecordingDot} />
          <Text style={styles.recordingTimerText}>{formatRecordingTime(recordingSeconds)}</Text>
        </View>
      ) : (
        <View style={styles.statusPill}>
          <View
            style={[
              styles.privacyStatusDot,
              { backgroundColor: blurredCount > 0 ? '#4ADE80' : '#94A3B8' },
            ]}
          />
          <Text style={styles.statusText}>
            {blurredCount > 0
              ? `${blurredCount} ${blurredCount === 1 ? 'Person' : 'People'} Blurred`
              : totalFaces > 0
                ? `${totalFaces} Detected · None Blurred`
                : 'Privacy Shield Active'}
          </Text>
        </View>
      )}

      {/* Right: Circular Frosted Glass Settings Button */}
      <TouchableOpacity
        style={styles.circularGlassButton}
        onPress={onOpenSettings}
        activeOpacity={0.7}
        accessibilityLabel="Camera Settings">
        <Ionicons name="options-outline" size={22} color="#FFFFFF" />
      </TouchableOpacity>
    </View>
  );
};

const styles = StyleSheet.create({
  headerContainer: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    zIndex: 20,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 20,
    paddingBottom: 12,
  },
  circularGlassButton: {
    width: 48,
    height: 48,
    borderRadius: 24,
    backgroundColor: 'rgba(255, 255, 255, 0.20)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.35)',
    alignItems: 'center',
    justifyContent: 'center',
    shadowColor: '#000000',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.25,
    shadowRadius: 8,
    elevation: 4,
  },
  statusPill: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 14,
    paddingVertical: 7,
    borderRadius: 20,
    backgroundColor: 'rgba(15, 20, 30, 0.55)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.15)',
  },
  privacyStatusDot: {
    width: 8,
    height: 8,
    borderRadius: 4,
    marginRight: 8,
  },
  statusText: {
    color: '#FFFFFF',
    fontSize: 13,
    fontWeight: '600',
    letterSpacing: 0.2,
  },
  recordingPill: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 7,
    borderRadius: 20,
    backgroundColor: 'rgba(220, 38, 38, 0.85)',
    borderWidth: 1,
    borderColor: '#EF4444',
  },
  redRecordingDot: {
    width: 9,
    height: 9,
    borderRadius: 4.5,
    backgroundColor: '#FFFFFF',
    marginRight: 8,
  },
  recordingTimerText: {
    color: '#FFFFFF',
    fontSize: 14,
    fontWeight: '700',
    letterSpacing: 0.5,
  },
});

export default CameraHeader;
