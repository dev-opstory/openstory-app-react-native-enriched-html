#import "EnrichedTextTouchHandler.h"
#import "ColorExtension.h"
#import "EnrichedTextView.h"
#import "HashtagChipUtils.h"
#import "LinkData.h"
#import "MentionParams.h"
#import "MentionStyleProps.h"
#import "StyleBase.h"

/** UITextView's own long-press threshold for starting a selection. */
static const NSTimeInterval kLongPressDuration = 0.5;

@implementation EnrichedTextTouchHandler {
  NSRange _activeRange;
  NSString *_activeAttrKey;
  id _activeValue;
  NSTimeInterval _touchBeganAt;
}

- (instancetype)initWithView:(EnrichedTextView *)view {
  if (self = [super init]) {
    _view = view;
  }
  return self;
}

- (void)handleTouchBeganAtPoint:(CGPoint)point {
  _touchBeganAt = NSProcessInfo.processInfo.systemUptime;
  NSUInteger charIndex = [self characterIndexAtPoint:point];
  NSRange range;
  NSString *key;
  id value = [self findClickableAt:charIndex range:&range key:&key];
  if (value) {
    _activeRange = range;
    _activeAttrKey = key;
    _activeValue = value;
    [self updateVisualsPressed:YES];
  }
}

- (void)handleTouchEndedAtPoint:(CGPoint)point {
  if (!_activeValue) {
    return;
  }

  NSUInteger charIndex = [self characterIndexAtPoint:point];
  // On selectable text a long press starts a selection; it is not a link tap.
  BOOL isSelecting = self.view.textView.selectable &&
                     NSProcessInfo.processInfo.systemUptime - _touchBeganAt >=
                         kLongPressDuration;
  if (!isSelecting && NSLocationInRange(charIndex, _activeRange)) {
    [self dispatchEvent];
  }

  [self updateVisualsPressed:NO];
  [self reset];
}

- (void)handleTouchCancelled {
  [self updateVisualsPressed:NO];
  [self reset];
}

- (NSUInteger)characterIndexAtPoint:(CGPoint)point {
  UITextView *tv = self.view.textView;
  NSLayoutManager *lm = tv.layoutManager;
  NSTextContainer *tc = tv.textContainer;

  CGPoint textOffset =
      CGPointMake(tv.textContainerInset.left, tv.textContainerInset.top);
  CGPoint locationInContainer =
      CGPointMake(point.x - textOffset.x, point.y - textOffset.y);

  // A chip is tappable over its whole pill, padding included.
  NSUInteger chipIndex =
      [HashtagChipUtils chipCharacterIndexAtPoint:locationInContainer
                                           inHost:self.view];
  if (chipIndex != NSNotFound) {
    return chipIndex;
  }

  NSUInteger glyphIndex = [lm glyphIndexForPoint:locationInContainer
                                 inTextContainer:tc];
  CGRect glyphRect = [lm boundingRectForGlyphRange:NSMakeRange(glyphIndex, 1)
                                   inTextContainer:tc];

  if (!CGRectContainsPoint(glyphRect, locationInContainer)) {
    return NSNotFound;
  }
  return [lm characterIndexForGlyphAtIndex:glyphIndex];
}

- (id)findClickableAt:(NSUInteger)idx
                range:(NSRangePointer)range
                  key:(NSString **)key {
  if (idx == NSNotFound || idx >= self.view.textView.textStorage.length)
    return nil;

  NSArray *keys =
      @[ @"EnrichedManualLink", @"EnrichedAutomaticLink", @"EnrichedMention" ];
  for (NSString *k in keys) {
    id val = [self.view.textView.textStorage
                    attribute:k
                      atIndex:idx
        longestEffectiveRange:range
                      inRange:NSMakeRange(
                                  0, self.view.textView.textStorage.length)];
    if (val) {
      *key = k;
      return val;
    }
  }
  return nil;
}

- (void)updateVisualsPressed:(BOOL)pressed {
  if (_activeValue != nil && _activeRange.length > 0 &&
      [HashtagChipUtils hasChipIn:self.view.textView.textStorage
                            range:_activeRange]) {
    [HashtagChipUtils setPressed:pressed range:_activeRange inHost:self.view];
    return;
  }
  if (pressed) {
    UIColor *color = nil;
    UIColor *bgColor = nil;

    if ([_activeAttrKey isEqualToString:@"EnrichedMention"]) {
      MentionParams *m = (MentionParams *)_activeValue;
      MentionStyleProps *mProps =
          [self.view.config mentionStylePropsForIndicator:m.indicator];
      color = [mProps pressColor];
      bgColor = [mProps pressBackgroundColor];
    } else {
      color = [self.view.config linkPressColor];
    }

    NSMutableDictionary *newAttrs = [[NSMutableDictionary alloc] init];
    if (color) {
      newAttrs[NSForegroundColorAttributeName] = color;
      newAttrs[NSUnderlineColorAttributeName] = color;
      newAttrs[NSStrikethroughColorAttributeName] = color;
    }
    if (bgColor) {
      newAttrs[NSBackgroundColorAttributeName] =
          [bgColor colorWithResolvedAlpha];
    }

    [self.view.textView.textStorage addAttributes:newAttrs range:_activeRange];
  } else {
    // REVERT using the Style Engine in the View
    for (StyleBase *style in self.view.stylesDict.allValues) {
      NSString *styleKey = [style getKey];
      // If the style key matches exactly (Mentions)
      // OR if both the style and the active key are Link-related
      BOOL isMatch = [styleKey isEqualToString:_activeAttrKey];
      BOOL isLinkMatch = ([_activeAttrKey containsString:@"Link"] &&
                          [styleKey containsString:@"Link"]);

      if (isMatch || isLinkMatch) {
        [style applyStyling:_activeRange];
      }
    }
  }
}

- (void)dispatchEvent {
  if ([_activeAttrKey containsString:@"Link"]) {
    [self.view emitOnLinkPressEvent:((LinkData *)_activeValue).url];
  } else if ([_activeAttrKey isEqualToString:@"EnrichedMention"]) {
    [self.view emitOnMentionPressEvent:(MentionParams *)_activeValue];
  }
}

- (void)reset {
  _activeValue = nil;
  _activeAttrKey = nil;
  _activeRange = NSMakeRange(0, 0);
}
@end
