/// <reference types="vite/client" />

// Vite handles CSS imports as side effects; declare them explicitly as well so
// editors using a newer TypeScript with noUncheckedSideEffectImports enabled
// do not report TS2882.
declare module '*.css' {}
