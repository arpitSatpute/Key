import { NativeEventEmitter, NativeModules } from 'react-native';
import { OverlayConfig } from '../types';

const { FloatingKeyModule } = NativeModules;

export const FloatingKeys = {
  startOverlay: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.startOverlay) return false;
    return FloatingKeyModule.startOverlay();
  },

  stopOverlay: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.stopOverlay) return false;
    return FloatingKeyModule.stopOverlay();
  },

  isOverlayRunning: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.isOverlayRunning) return false;
    return FloatingKeyModule.isOverlayRunning();
  },

  showOverlay: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.showOverlay) return false;
    return FloatingKeyModule.showOverlay();
  },

  hideOverlay: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.hideOverlay) return false;
    return FloatingKeyModule.hideOverlay();
  },

  toggleOverlay: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.toggleOverlay) return false;
    return FloatingKeyModule.toggleOverlay();
  },

  toggleVolumeDial: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.toggleVolumeDial) return false;
    return FloatingKeyModule.toggleVolumeDial();
  },

  updateOverlayConfiguration: async (config: OverlayConfig): Promise<boolean> => {
    if (!FloatingKeyModule?.updateOverlayConfiguration) return false;
    const jsonString = JSON.stringify(config);
    return FloatingKeyModule.updateOverlayConfiguration(jsonString);
  },

  getOverlayConfiguration: async (): Promise<OverlayConfig | null> => {
    if (!FloatingKeyModule?.getOverlayConfiguration) return null;
    try {
      const raw = await FloatingKeyModule.getOverlayConfiguration();
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      console.warn('Failed to parse overlay configuration', e);
      return null;
    }
  },

  resetOverlayConfiguration: async (): Promise<OverlayConfig | null> => {
    if (!FloatingKeyModule?.resetOverlayConfiguration) return null;
    try {
      const raw = await FloatingKeyModule.resetOverlayConfiguration();
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      console.warn('Failed to parse reset overlay configuration', e);
      return null;
    }
  },

  getBootAutoStartEnabled: async (): Promise<boolean> => {
    if (!FloatingKeyModule?.getBootAutoStartEnabled) return true;
    return FloatingKeyModule.getBootAutoStartEnabled();
  },

  setBootAutoStartEnabled: async (enabled: boolean): Promise<boolean> => {
    if (!FloatingKeyModule?.setBootAutoStartEnabled) return enabled;
    return FloatingKeyModule.setBootAutoStartEnabled(enabled);
  },

  subscribeToConfigChanges: (callback: (config: OverlayConfig) => void): (() => void) => {
    if (!FloatingKeyModule) return () => {};
    const emitter = new NativeEventEmitter(FloatingKeyModule);
    const subscription = emitter.addListener('onOverlayConfigChanged', (raw: unknown) => {
      try {
        if (typeof raw === 'string' && raw.length > 0) {
          callback(JSON.parse(raw));
        }
      } catch (e) {
        console.warn('Failed to parse onOverlayConfigChanged payload', e);
      }
    });
    return () => subscription.remove();
  },
};
