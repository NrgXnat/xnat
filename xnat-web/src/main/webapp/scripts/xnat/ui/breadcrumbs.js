/*
 * web: breadcrumbs.js
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

/*!
 * Breadcrumb navigation
 */

var XNAT = getObject(XNAT||{});

(function(XNAT){

    var breadcrumbs;

    XNAT.ui = getObject(XNAT.ui||{});
    XNAT.ui.breadcrumbs = breadcrumbs = getObject(XNAT.ui.breadcrumbs||{});

    // A crumb's id, type, label and link are stored values: a project's display name, a subject's label in the
    // project. They go into the markup as text. A value saved from a form is stored with its entities encoded, so
    // those are decoded first and the user sees what was typed.
    function text(value){
        var s = (value === undefined || value === null) ? '' : String(value);
        s = s.replace(/&(amp|lt|gt|quot|apos|#39|#x27);/gi, function(match, name){
            switch (name.toLowerCase()) {
                case 'amp': return '&';
                case 'lt': return '<';
                case 'gt': return '>';
                case 'quot': return '"';
                default: return "'";
            }
        });
        return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    breadcrumbs.render = function(parent, crumbArray){

        // maybe don't even render a breadcrumb for the project page?
        if (window.isProjectPage){
            return false;
        }

        var output = '',
            len = crumbArray.length,
            i = -1,
            crumb = {},
            html = '',
            last = false;

        while (++i < len){

            crumb = crumbArray[i];

            html = '<span class="crumb">';

            html += '<a href="' + text(crumb.link || '#') + '"';

            if (i === len-1){
                last = true;
                html += ' class="last"'
            }

            if (crumb.id){
                html += ' id="breadcrumb-' + text(crumb.id) + '"';
                html += ' data-id="' + text(crumb.id) + '"';
            }

            if (crumb.type && !last){
                html += ' data-type="' + text(crumb.type) + '"';
                html += '>' + text(crumb.type) + ': ';
            }
            else {
                html += '>';
            }

            html += text(crumb.label || '');
            html += '</a>';

            if (i < len-1){
                html += '&nbsp; &gt; &nbsp;';
            }

            html += '</span>';

            output += html;
        }

        $(parent).html(output);

    };

})(XNAT);
