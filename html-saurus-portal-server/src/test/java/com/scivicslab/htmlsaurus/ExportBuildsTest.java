package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** {@link ExportBuilds}: the rebuild of an export, replaced in message order. */
class ExportBuildsTest {

    private static PortalServer.Project project() {
        return new PortalServer.Project("p", Path.of("/p"), Path.of("/p/static"), Path.of("/p/index"), null);
    }

    @Test
    void aReplacementIsSeenByEveryAskThatFollowsIt() throws Exception {
        ActorSystem system = new ActorSystem("export-builds-test", 1);
        try {
            ActorRef<ExportBuilds> builds = ExportBuilds.host(system, proj -> () -> false);
            assertFalse(builds.ask(b -> b.forProject(project())).join().rebuildHtml());
            builds.tell(b -> b.replace(proj -> () -> true)).join();
            assertTrue(builds.ask(b -> b.forProject(project())).join().rebuildHtml());
        } finally {
            system.terminate();
        }
    }
}
