#pragma once
#import <UIKit/UIKit.h>

@class EnrichedTextInputView;

/**
 * OpenStory, temporary: reports to Sentry when a hashtag-chip input ends up
 * shorter than its laid-out text, which clips the last line and hides text
 * typed below it. Device-only so far (not reproducible on the simulator).
 * Sentry is reached through the ObjC runtime, so the library does not link it
 * and the call is a no-op without it.
 */
@interface InputHeightDiagnostics : NSObject

/** Checks the input once its frame has had time to follow a text change. */
+ (void)scheduleCheckFor:(EnrichedTextInputView *)input;

@end
