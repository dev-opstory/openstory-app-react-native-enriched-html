#import "EnrichedTextTextView.h"
#import "EnrichedTextTouchHandler.h"
#import "EnrichedTextView.h"
#import "HtmlParser.h"
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>

/** A touch held this long is a long press, which selects text by itself. */
static const NSTimeInterval kMaxTapDuration = 0.4;
/** A finger that moved farther than this was scrolling or dragging a handle. */
static const CGFloat kMaxTapDistance = 10;
/** Reach of a selection handle around its end of the selection. */
static const CGFloat kHandleReach = 22;

// OpenStory: UITextView clears a selection only once a tap can no longer become
// a double tap, which reads as lag. While text is selected, this watches for
// taps outside it and clears on touch up. It is its own object because
// UITextView is already the delegate of gestures it adds to itself.
@interface EnrichedOutsideTapObserver : NSObject <UIGestureRecognizerDelegate>
- (instancetype)initWithTextView:(UITextView *)textView;
/** Watches taps in the root view, or stops when it is nil. */
- (void)observeIn:(UIView *)root;
@end

@implementation EnrichedOutsideTapObserver {
  __weak UITextView *_textView;
  UITapGestureRecognizer *_recognizer;
  NSTimeInterval _beganAt;
  CGPoint _start;
  NSRange _selectionAtStart;
}

- (instancetype)initWithTextView:(UITextView *)textView {
  if (self = [super init]) {
    _textView = textView;
    _recognizer =
        [[UITapGestureRecognizer alloc] initWithTarget:self
                                                action:@selector(handleTap)];
    _recognizer.cancelsTouchesInView = NO;
    _recognizer.delaysTouchesEnded = NO;
    _recognizer.delegate = self;
  }
  return self;
}

- (void)dealloc {
  [_recognizer.view removeGestureRecognizer:_recognizer];
}

- (void)observeIn:(UIView *)root {
  if (_recognizer.view == root) {
    return;
  }
  [_recognizer.view removeGestureRecognizer:_recognizer];
  [root addGestureRecognizer:_recognizer];
}

- (void)handleTap {
  UITextView *textView = _textView;
  CGPoint end = [_recognizer locationInView:nil];
  BOOL isTap =
      NSProcessInfo.processInfo.systemUptime - _beganAt <= kMaxTapDuration &&
      hypot(end.x - _start.x, end.y - _start.y) <= kMaxTapDistance;
  // A selection that changed under the finger belongs to this very touch.
  if (textView == nil || !isTap ||
      !NSEqualRanges(textView.selectedRange, _selectionAtStart) ||
      [self isPointOnSelection:[_recognizer locationInView:textView]]) {
    return;
  }
  textView.selectedRange = NSMakeRange(textView.selectedRange.location, 0);
}

- (BOOL)isPointOnSelection:(CGPoint)point {
  UITextRange *selection = _textView.selectedTextRange;
  if (selection == nil) {
    return NO;
  }
  for (UITextSelectionRect *selectionRect in
       [_textView selectionRectsForRange:selection]) {
    BOOL isHandle = selectionRect.containsStart || selectionRect.containsEnd;
    CGFloat reach = isHandle ? kHandleReach : 0;
    if (CGRectContainsPoint(CGRectInset(selectionRect.rect, -reach, -reach),
                            point)) {
      return YES;
    }
  }
  return NO;
}

- (BOOL)gestureRecognizer:(UIGestureRecognizer *)gestureRecognizer
       shouldReceiveTouch:(UITouch *)touch {
  _beganAt = NSProcessInfo.processInfo.systemUptime;
  _start = [touch locationInView:nil];
  _selectionAtStart = _textView.selectedRange;
  return YES;
}

- (BOOL)gestureRecognizer:(UIGestureRecognizer *)gestureRecognizer
    shouldRecognizeSimultaneouslyWithGestureRecognizer:
        (UIGestureRecognizer *)other {
  return YES;
}

@end

@implementation EnrichedTextTextView {
  EnrichedOutsideTapObserver *_outsideTapObserver;
}

- (void)updateOutsideTapObserver {
  BOOL hasSelection =
      self.window != nil && self.selectable && self.selectedRange.length > 0;
  if (hasSelection && _outsideTapObserver == nil) {
    _outsideTapObserver =
        [[EnrichedOutsideTapObserver alloc] initWithTextView:self];
  }
  [_outsideTapObserver observeIn:hasSelection ? [self touchRootView] : nil];
}

// The view React Native handles touches on. Any higher (the window), and its
// touch handler would wait for our recognizer to fail before every press.
- (UIView *)touchRootView {
  Class touchHandlerClass = NSClassFromString(@"RCTSurfaceTouchHandler");
  for (UIView *view = self.superview; view != nil; view = view.superview) {
    for (UIGestureRecognizer *recognizer in view.gestureRecognizers) {
      if ([recognizer isKindOfClass:touchHandlerClass]) {
        return view;
      }
    }
  }
  return nil;
}

- (void)didMoveToWindow {
  [super didMoveToWindow];
  [self updateOutsideTapObserver];
}

// A non-scrolling UITextView sizes its container to its own bounds, and TextKit
// truncates whatever does not fit that height. Yoga hands the view its measured
// height through float32 layout, so a box measured at exactly two lines can
// arrive a few ten-thousandths of a point short — enough for TextKit to drop
// the second line behind an ellipsis, depending only on where the view sits on
// the page. The box already has the height measureSize asked for, and
// maximumNumberOfLines does the truncating the numberOfLines prop asks for, so
// the container height does nothing but add that failure. Unbound it.
- (void)layoutSubviews {
  [super layoutSubviews];
  NSTextContainer *container = self.textContainer;
  if (container.size.height != CGFLOAT_MAX) {
    container.size = CGSizeMake(container.size.width, CGFLOAT_MAX);
  }
}

// OpenStory: the room left of a chip's text belongs to the character before it,
// so a long press on the pill's left end picked the previous word. Anywhere on
// the pill now lands in the chip. Not while text is selected: a dragged handle
// asks here too, and with both ends on one position the selection was dropped.
- (UITextPosition *)closestPositionToPoint:(CGPoint)point {
  EnrichedTextView *host = self.host;
  if (host != nullptr && host.hashtagChipsEnabled &&
      self.selectedRange.length == 0) {
    UIEdgeInsets inset = self.textContainerInset;
    NSUInteger chipStart = [HashtagChipUtils
        chipCharacterIndexAtPoint:CGPointMake(point.x - inset.left,
                                              point.y - inset.top)
                           inHost:host];
    if (chipStart != NSNotFound) {
      UITextPosition *position =
          [self positionFromPosition:self.beginningOfDocument
                              offset:(NSInteger)chipStart + 1];
      if (position != nil) {
        return position;
      }
    }
  }
  return [super closestPositionToPoint:point];
}

- (void)copy:(id)sender {
  EnrichedTextView *host = self.host;
  if (host == nullptr) {
    return;
  }

  // remove zero width spaces before copying the text
  NSString *plainText = [host.textView.textStorage.string
      substringWithRange:host.textView.selectedRange];
  NSString *fixedPlainText =
      [plainText stringByReplacingOccurrencesOfString:@"\u200B" withString:@""];

  NSString *parsedHtml =
      [HtmlParser parseToHtmlFromRange:host.textView.selectedRange host:host];
  if (host.hashtagChipsEnabled) {
    // A chip's mention only marks it for drawing. Copied, a hashtag is plain
    // `#tag` text, or pasting it into an editor would insert a mention.
    parsedHtml = [parsedHtml
        stringByReplacingOccurrencesOfString:@"</?mention[^>]*>"
                                  withString:@""
                                     options:NSRegularExpressionSearch
                                       range:NSMakeRange(0, parsedHtml.length)];
  }

  NSMutableAttributedString *attrStr = [[host.textView.textStorage
      attributedSubstringFromRange:host.textView.selectedRange] mutableCopy];
  NSRange fullAttrStrRange = NSMakeRange(0, attrStr.length);
  [attrStr.mutableString replaceOccurrencesOfString:@"\u200B"
                                         withString:@""
                                            options:0
                                              range:fullAttrStrRange];

  NSData *rtfData =
      [attrStr dataFromRange:NSMakeRange(0, attrStr.length)
          documentAttributes:@{
            NSDocumentTypeDocumentAttribute : NSRTFTextDocumentType
          }
                       error:nullptr];

  UIPasteboard *pasteboard = [UIPasteboard generalPasteboard];
  [pasteboard setItems:@[ @{
                UTTypeUTF8PlainText.identifier : fixedPlainText,
                UTTypeHTML.identifier : parsedHtml,
                UTTypeRTF.identifier : rtfData
              } ]];
}

- (void)touchesBegan:(NSSet<UITouch *> *)touches withEvent:(UIEvent *)event {
  if (touches.count == 1) {
    UITouch *touch = touches.anyObject;
    CGPoint point = [touch locationInView:self];
    [self.touchHandler handleTouchBeganAtPoint:point];
  }
  [super touchesBegan:touches withEvent:event];
}

- (void)touchesEnded:(NSSet<UITouch *> *)touches withEvent:(UIEvent *)event {
  if (touches.count == 1) {
    UITouch *touch = touches.anyObject;
    CGPoint point = [touch locationInView:self];
    [self.touchHandler handleTouchEndedAtPoint:point];
  }
  [super touchesEnded:touches withEvent:event];
}

- (void)touchesCancelled:(NSSet<UITouch *> *)touches
               withEvent:(UIEvent *)event {
  [self.touchHandler handleTouchCancelled];
  [super touchesCancelled:touches withEvent:event];
}

@end
