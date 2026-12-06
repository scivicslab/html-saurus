package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.util.function.Function;

/**
 * How an export rebuilds a project's HTML: the builder by default, and a rebuild a test plugs in to hold the export up.
 *
 * <p>A plain POJO hosted as an actor, so a replacement made on one thread is seen by the request threads that read it
 * afterwards, in message order, with no flag shared between them.</p>
 */
final class ExportBuilds {

    /** The name of the actor in the portal's {@link ActorSystem}. */
    static final String ACTOR = "export-builds";

    private Function<PortalServer.Project, PdfExportJob.HtmlBuild> build;

    ExportBuilds(Function<PortalServer.Project, PdfExportJob.HtmlBuild> build) {
        this.build = build;
    }

    void replace(Function<PortalServer.Project, PdfExportJob.HtmlBuild> replacement) {
        this.build = replacement;
    }

    PdfExportJob.HtmlBuild forProject(PortalServer.Project project) {
        return build.apply(project);
    }

    static ActorRef<ExportBuilds> host(ActorSystem system, Function<PortalServer.Project, PdfExportJob.HtmlBuild> build) {
        return system.actorOf(ACTOR, new ExportBuilds(build));
    }
}
