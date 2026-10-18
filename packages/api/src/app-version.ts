// @boundaries-ignore root release metadata
import { version } from "../../../package.json";

declare const __APP_VERSION__: string;

export const appVersion = typeof __APP_VERSION__ === "undefined" ? version : __APP_VERSION__;
