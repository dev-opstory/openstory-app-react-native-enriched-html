#pragma once
#import "EnrichedViewHost.h"
#import <UIKit/UIKit.h>

NS_ASSUME_NONNULL_BEGIN

/**
 * OpenStory: hashtags in a community post body drawn as chips while composing.
 *
 * Decoration only. The text stays plain `#tag`, so the HTML the input emits is
 * unchanged. The chip looks like the one the app's post detail draws: a pill
 * behind the token, the tag in a 14pt medium font, and a 30pt line with its
 * pill centred. Font, paragraph style and baseline offset are swapped on the
 * token's characters with the originals saved under marker keys, the colour
 * is painted at draw time from a marker the parser ignores, and `NSKern` on the
 * characters either side makes room for the padding. That kern carries
 * `HashtagChipKernAttributeName` so it can be told apart from the epsilon kern
 * ZeroWidthSpaceUtils puts on zero-width spaces.
 *
 * Recognition matches the server's (openstory-web rich-text-core): a `#` at the
 * start of a line or after whitespace, then everything up to the next
 * whitespace; at least one character other than `#`; at most 100 code points.
 * A token that holds the caret while the input is focused is still being typed
 * and stays plain, and a token inside a link keeps the link.
 */
extern NSAttributedStringKey const HashtagChipKernAttributeName;
/** Marks a chip's characters; the layout manager paints them in
 * `chipTextColor`. */
extern NSAttributedStringKey const HashtagChipTextAttributeName;

/** A view that can draw hashtag chips: the composer's input and the viewer. */
@protocol HashtagChipHost <EnrichedViewHost>
@property(nonatomic) BOOL hashtagChipsEnabled;
/** The chips on screen, as `HashtagChipUtils` found them. */
@property(nonatomic, copy) NSArray<NSDictionary *> *hashtagChips;
@end

/**
 * Moves a line that starts with a chip right by the chip's left padding, so the
 * pill begins at the text's edge with the `#` inside it, as in the post detail.
 * Kern cannot do it: it widens the character before the chip, and a line start
 * has none. Set as the input's layout manager delegate while chips are on.
 */
@interface HashtagChipLayoutDelegate : NSObject <NSLayoutManagerDelegate>
@property(nonatomic, weak) id<HashtagChipHost> input;
@end

@interface HashtagChipUtils : NSObject

+ (UIColor *)chipTextColor;

/** Height of a line that holds a chip (30pt, scaled with the font). */
+ (CGFloat)chipLineHeightIn:(id<HashtagChipHost>)input;

/** Whether any chip character lies in `range`. */
+ (BOOL)hasChipIn:(NSAttributedString *)text range:(NSRange)range;

/**
 * What the chip lines add to `text`'s height at `width` over a plain layout,
 * for `measureSize:`, which measures without the layout manager delegate.
 */
+ (CGFloat)extraHeightFor:(NSAttributedString *)text
                    width:(CGFloat)width
                    input:(id<HashtagChipHost>)input;

/** Recomputes the chips and their spacing. No-op while IME composition is
 * active. */
+ (void)refreshInInput:(id<HashtagChipHost>)input;

/**
 * The viewer's chips. The app decides there which tokens are hashtags (only the
 * ones the server indexed) and marks them as `<mention indicator="#"
 * chip="1">`, so a tap reports through `onMentionPress`. Turns
 * `hashtagChipsEnabled` on when the rendered text holds any.
 */
+ (void)applyMentionChipsInHost:(id<HashtagChipHost>)host;

/** The index of the chip whose pill holds `point` (container coordinates), or
 * NSNotFound. */
+ (NSUInteger)chipCharacterIndexAtPoint:(CGPoint)point
                                 inHost:(id<HashtagChipHost>)host;

/** `range` widened to take in every chip it cuts through. */
+ (NSRange)rangeCoveringChips:(NSRange)range inHost:(id<HashtagChipHost>)host;

/** Draws the chip at `range` pressed, or back to normal. */
+ (void)setPressed:(BOOL)pressed
             range:(NSRange)range
            inHost:(id<HashtagChipHost>)host;

/** Removes every chip attribute, for when the prop is switched off. */
+ (void)clearInInput:(id<HashtagChipHost>)input;

/** Draws the pills that intersect `visibleCharRange`. */
+ (void)drawChipsInInput:(id<HashtagChipHost>)input
           layoutManager:(NSLayoutManager *)layoutManager
                  origin:(CGPoint)origin
        visibleCharRange:(NSRange)visibleCharRange;

@end

NS_ASSUME_NONNULL_END
