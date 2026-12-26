/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** Set by the JellyReco PC workflow, from the VERSION file. */
  readonly VITE_APP_VERSION?: string;
}
