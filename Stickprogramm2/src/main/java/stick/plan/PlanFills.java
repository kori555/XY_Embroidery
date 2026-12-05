package stick.plan;

import stick.fill.FillGenerator;
import stick.fill.Fills;
import stick.settings.FillType;
import stick.settings.OutlineType;

/**
 * Woher die Planung ihre Stichgeneratoren nimmt. Im Programm immer {@link Fills};
 * Tests setzen eigene, einfache Generatoren ein, um die Planung unabhängig von den
 * Füllungen zu prüfen.
 */
interface PlanFills {

    /** Generator einer aufgelösten Stichart (nicht AUTO, nicht NONE). */
    FillGenerator fill(FillType type);

    /** Randgenerator, {@code null} bei {@link OutlineType#NONE}. */
    FillGenerator outline(OutlineType type);

    FillGenerator underlay();

    PlanFills STANDARD = new PlanFills() {
        @Override
        public FillGenerator fill(FillType type) {
            return Fills.generatorFor(type);
        }

        @Override
        public FillGenerator outline(OutlineType type) {
            return Fills.outlineFor(type);
        }

        @Override
        public FillGenerator underlay() {
            return Fills.underlay();
        }
    };
}
