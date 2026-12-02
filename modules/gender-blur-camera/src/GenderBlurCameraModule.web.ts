const unsupported = async (): Promise<never> => {
  throw new Error('GenderBlurCamera is only supported on native mobile devices');
};

export default {
  isAvailable: () => false,
  takePictureAsync: unsupported,
  startRecordingAsync: unsupported,
  stopRecordingAsync: unsupported,
  saveToCameraFolderAsync: unsupported,
  renderBlurredVideoAsync: unsupported,
  renderBlurredPhotoAsync: unsupported,
  findSubjectAtAsync: unsupported,
  deleteFilesAsync: async () => {},
  addListener: () => ({ remove: () => {} }),
};
