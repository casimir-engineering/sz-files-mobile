// The panel imports Tauri's dialog plugin only inside Tauri, which SZ Files is not: this stands in for it in the build.
export const open = async (): Promise<null> => null;
