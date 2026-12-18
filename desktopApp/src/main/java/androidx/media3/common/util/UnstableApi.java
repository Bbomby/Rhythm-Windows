/* Desktop stand-in for Media3's @UnstableApi marker. */
package androidx.media3.common.util;

import java.lang.annotation.*;

@Retention(RetentionPolicy.CLASS)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.PACKAGE})
public @interface UnstableApi {}
