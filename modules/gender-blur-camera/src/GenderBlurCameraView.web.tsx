import React, { forwardRef } from 'react';
import { View, Text, StyleSheet } from 'react-native';
import type { GenderBlurCameraProps, GenderBlurCameraRef } from './GenderBlurCamera.types';

export const GenderBlurCameraView = forwardRef<GenderBlurCameraRef, GenderBlurCameraProps>(
  (props, ref) => {
    return (
      <View style={[styles.container, props.style]}>
        <Text style={styles.text}>Gender Blur Camera is supported on iOS & Android native devices.</Text>
      </View>
    );
  }
);

GenderBlurCameraView.displayName = 'GenderBlurCameraViewWeb';

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: '#0A0A0F',
    alignItems: 'center',
    justifyContent: 'center',
    padding: 24,
  },
  text: {
    color: '#8E9BAE',
    textAlign: 'center',
    fontSize: 16,
  },
});

export default GenderBlurCameraView;
