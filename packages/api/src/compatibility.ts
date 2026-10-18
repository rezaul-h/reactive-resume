import { env } from "@reactive-resume/env/server";

// Raise only after the required builds are live in both stores.
const DEFAULT_MINIMUM_APP_BUILD = { ios: 10, android: 10 } as const;

export const minimumAppBuild = {
	ios: env.MOBILE_IOS_MIN_BUILD ?? DEFAULT_MINIMUM_APP_BUILD.ios,
	android: env.MOBILE_ANDROID_MIN_BUILD ?? DEFAULT_MINIMUM_APP_BUILD.android,
};
