#import "InputHeightDiagnostics.h"
#import "EnrichedTextInputView.h"
#import "HashtagChipUtils.h"
#import <objc/message.h>
#import <objc/runtime.h>

static const char kGenerationKey = 0;
static const char kReportedKey = 0;
// Long enough for the height state update to reach the frame.
static const NSTimeInterval kSettleDelay = 0.6;
// More than this is a real clip, not float rounding.
static const CGFloat kTolerance = 1;
static const NSUInteger kMaxReportsPerLaunch = 5;
static const NSUInteger kMaxLines = 40;
static NSUInteger gReportCount = 0;

static NSString *Pt(CGFloat value) {
  return [NSString stringWithFormat:@"%.2f", value];
}

/** SentrySDK.captureMessage(_:block:), when Sentry is in the app. */
static void CaptureInSentry(NSString *message, NSDictionary<NSString *, id> *extras) {
  Class sdk = NSClassFromString(@"_TtC6Sentry9SentrySDK")
                  ?: NSClassFromString(@"SentrySDK");
  SEL capture = NSSelectorFromString(@"captureMessage:withScopeBlock:");
  if (sdk == nil || ![sdk respondsToSelector:capture]) {
    return;
  }
  void (^configure)(id) = ^(id scope) {
    SEL setLevel = NSSelectorFromString(@"setLevel:");
    if ([scope respondsToSelector:setLevel]) {
      // kSentryLevelWarning
      ((void (*)(id, SEL, NSUInteger))objc_msgSend)(scope, setLevel, 3);
    }
    SEL setFingerprint = NSSelectorFromString(@"setFingerprint:");
    if ([scope respondsToSelector:setFingerprint]) {
      ((void (*)(id, SEL, id))objc_msgSend)(scope, setFingerprint,
                                            @[ @"enriched-input-clipped" ]);
    }
    SEL setTag = NSSelectorFromString(@"setTagValue:forKey:");
    if ([scope respondsToSelector:setTag]) {
      ((void (*)(id, SEL, id, id))objc_msgSend)(scope, setTag, @"input-height",
                                                @"diagnostic");
    }
    SEL setExtra = NSSelectorFromString(@"setExtraValue:forKey:");
    if ([scope respondsToSelector:setExtra]) {
      [extras enumerateKeysAndObjectsUsingBlock:^(NSString *key, id value,
                                                  BOOL *stop) {
        ((void (*)(id, SEL, id, id))objc_msgSend)(scope, setExtra, value, key);
      }];
    }
  };
  ((id (*)(id, SEL, id, id))objc_msgSend)(sdk, capture, message, configure);
}

@implementation InputHeightDiagnostics

+ (void)scheduleCheckFor:(EnrichedTextInputView *)input {
  if (input == nil || !input->hashtagChipsEnabled ||
      gReportCount >= kMaxReportsPerLaunch ||
      objc_getAssociatedObject(input, &kReportedKey) != nil) {
    return;
  }
  NSUInteger generation =
      [objc_getAssociatedObject(input, &kGenerationKey) unsignedIntegerValue] +
      1;
  objc_setAssociatedObject(input, &kGenerationKey, @(generation),
                           OBJC_ASSOCIATION_RETAIN_NONATOMIC);

  __weak EnrichedTextInputView *weakInput = input;
  dispatch_after(
      dispatch_time(DISPATCH_TIME_NOW, (int64_t)(kSettleDelay * NSEC_PER_SEC)),
      dispatch_get_main_queue(), ^{
        EnrichedTextInputView *strongInput = weakInput;
        if (strongInput == nil ||
            [objc_getAssociatedObject(strongInput, &kGenerationKey)
                unsignedIntegerValue] != generation) {
          return;
        }
        [self check:strongInput];
      });
}

+ (void)check:(EnrichedTextInputView *)input {
  UITextView *textView = input->textView;
  if (input.window == nil || textView.markedTextRange != nil ||
      gReportCount >= kMaxReportsPerLaunch ||
      objc_getAssociatedObject(input, &kReportedKey) != nil) {
    return;
  }

  NSLayoutManager *layoutManager = textView.layoutManager;
  NSTextContainer *container = textView.textContainer;
  [layoutManager ensureLayoutForTextContainer:container];
  CGRect used = [layoutManager usedRectForTextContainer:container];
  CGRect extraLine = layoutManager.extraLineFragmentRect;
  UIEdgeInsets inset = textView.textContainerInset;
  CGFloat textBottom = MAX(CGRectGetMaxY(used), CGRectGetMaxY(extraLine)) +
                       inset.top + inset.bottom;

  CGFloat frameHeight = input.bounds.size.height;
  CGFloat textViewHeight = textView.bounds.size.height;
  CGFloat width = textView.bounds.size.width;
  CGFloat measured = [input measureSize:width].height;
  CGFloat chipExtra = [HashtagChipUtils extraHeightFor:textView.textStorage
                                                 width:width
                                                 input:input];

  // A scrolling input with a max height clips on purpose.
  BOOL clipped = !textView.scrollEnabled &&
                 textBottom > MIN(frameHeight, textViewHeight) + kTolerance;
  BOOL underMeasured = textBottom > measured + kTolerance;
  if (!clipped && !underMeasured) {
    return;
  }

  // Each line: y, height, used height, whether it holds a chip. No text.
  NSTextStorage *storage = textView.textStorage;
  NSMutableArray<NSString *> *lines = [NSMutableArray array];
  NSRange glyphs = [layoutManager glyphRangeForTextContainer:container];
  [layoutManager
      enumerateLineFragmentsForGlyphRange:glyphs
                               usingBlock:^(CGRect rect, CGRect usedRect,
                                            NSTextContainer *c,
                                            NSRange lineGlyphs, BOOL *stop) {
                                 NSRange chars = [layoutManager
                                     characterRangeForGlyphRange:lineGlyphs
                                                actualGlyphRange:NULL];
                                 [lines
                                     addObject:
                                         [NSString
                                             stringWithFormat:
                                                 @"y=%@ h=%@ used=%@ chip=%d",
                                                 Pt(rect.origin.y),
                                                 Pt(rect.size.height),
                                                 Pt(usedRect.size.height),
                                                 [HashtagChipUtils
                                                     hasChipIn:storage
                                                         range:chars]]];
                                 if (lines.count >= kMaxLines) {
                                   *stop = YES;
                                 }
                               }];
  if (!CGRectIsEmpty(extraLine)) {
    [lines addObject:[NSString stringWithFormat:@"extra y=%@ h=%@",
                                                Pt(extraLine.origin.y),
                                                Pt(extraLine.size.height)]];
  }

  EnrichedConfig *config = input->config;
  NSDictionary<NSString *, id> *extras = @{
    @"kind" : clipped && underMeasured ? @"clipped+underMeasured"
              : clipped                ? @"clipped"
                                       : @"underMeasured",
    @"textBottom" : Pt(textBottom),
    @"frameHeight" : Pt(frameHeight),
    @"textViewHeight" : Pt(textViewHeight),
    @"measuredHeight" : Pt(measured),
    @"chipExtra" : Pt(chipExtra),
    @"chipLineHeight" : Pt([HashtagChipUtils chipLineHeightIn:input]),
    @"primaryLineHeight" : Pt([config primaryLineHeight]),
    @"scaledPrimaryLineHeight" : Pt([config scaledPrimaryLineHeight]),
    @"width" : Pt(width),
    @"contentOffsetY" : Pt(textView.contentOffset.y),
    @"contentSizeHeight" : Pt(textView.contentSize.height),
    @"textLength" : @(storage.length),
    @"chipCount" : @(input->hashtagChips.count),
    @"selection" : NSStringFromRange(textView.selectedRange),
    @"firstResponder" : @(textView.isFirstResponder),
    @"lines" : lines,
  };
  objc_setAssociatedObject(input, &kReportedKey, @YES,
                           OBJC_ASSOCIATION_RETAIN_NONATOMIC);
  gReportCount++;
  NSLog(@"[InputHeightDiagnostics] %@", extras);
  CaptureInSentry(@"EnrichedTextInput text taller than its frame", extras);
}

@end
