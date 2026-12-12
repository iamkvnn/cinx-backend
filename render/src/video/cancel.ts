import { makeCancelSignal, type CancelSignal } from "@remotion/renderer";

/** What one running build hands to its renderer, and what it asks afterwards. */
export interface BuildControl {
  cancelSignal: CancelSignal;
  readonly cancelled: boolean;
  /** Called by the renderer's progress; a cancellation reports it as the seconds already rendered. */
  setRenderedFrames(frames: number): void;
  readonly renderedFrames: number;
  end(): void;
}

const PENDING_TTL_MS = 10 * 60_000;
const PENDING_MAX = 1000;

/**
 * Builds that are running here, by build id, so `learning.lesson.build.cancel.requested` can reach the right render. A cancel
 * for a build that has not started (it may still be queued behind one) is remembered for a few minutes and applies when it begins.
 */
export class CancelRegistry {
  private readonly running = new Map<string, () => void>();
  private readonly early = new Map<string, number>();

  constructor(private readonly now: () => number = Date.now) {}

  begin(buildId: string): BuildControl {
    const { cancelSignal, cancel } = makeCancelSignal();
    const state = { cancelled: false, frames: 0 };
    const trigger = () => {
      if (state.cancelled) return;
      state.cancelled = true;
      cancel();
    };
    this.running.set(buildId, trigger);
    const asked = this.early.get(buildId);
    this.early.delete(buildId);
    if (asked !== undefined && this.now() - asked < PENDING_TTL_MS) trigger();
    return {
      cancelSignal,
      get cancelled() {
        return state.cancelled;
      },
      setRenderedFrames: (frames) => {
        state.frames = frames;
      },
      get renderedFrames() {
        return state.frames;
      },
      end: () => {
        this.running.delete(buildId);
      },
    };
  }

  /** True when a running build was told to stop. */
  cancel(buildId: string): boolean {
    const trigger = this.running.get(buildId);
    if (trigger) {
      trigger();
      return true;
    }
    this.prune();
    this.early.set(buildId, this.now());
    return false;
  }

  private prune() {
    const cutoff = this.now() - PENDING_TTL_MS;
    for (const [id, at] of this.early) if (at < cutoff) this.early.delete(id);
    while (this.early.size >= PENDING_MAX) this.early.delete(this.early.keys().next().value as string);
  }
}
