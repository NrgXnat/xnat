/*
 * xnat-web/src/main/webapp/scripts/triage/Triage_resource_review.js
 * XNAT http://www.xnat.org
 *
 * Released under the Simplified BSD.
 */
XNAT.app.TriageResourceReviewer = XNAT.app.TriageResourceReviewer || {};

XNAT.app.TriageResourceReviewer={
	escapeHtml:function(value){
		return String(value==null?'':value).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;');
	},
	// Encodes each path segment after /files/: the listing's URIs carry raw file names, so a # or ? would cut the URL short.
	encodeFilePath:function(uri){
		var marker='/files/';
		var index=uri.indexOf(marker);
		if(index<0){
			return uri;
		}
		var head=uri.substring(0,index+marker.length);
		var segments=uri.substring(index+marker.length).split('/');
		for(var i=0;i<segments.length;i++){
			// encodeURIComponent leaves !'()* as they are; the server only finds a name with ' in it when it is encoded.
			segments[i]=encodeURIComponent(segments[i]).replace(/[!'()*]/g,function(c){return '%'+c.charCodeAt(0).toString(16).toUpperCase();});
		}
		return head+segments.join('/');
	},
	// FSOURCE lists the uploaded file names joined with <br>: show them as a comma-separated list.
	sourceLabel:function(fsource){
		return String(fsource==null?'':fsource).split(/<br\s*\/?>/i).filter(function(name){return name.length>0;}).join(', ');
	},
	// Reads the values from the button's data attributes, so names with quotes or markup cannot break out of a script.
	requestReviewFrom:function(button){
		this.requestReview(button.getAttribute('data-url'),button.getAttribute('data-resource'),button.getAttribute('data-source'));
	},
	formatFileSize:function(bytes){
		if(bytes==null || isNaN(bytes)){
			return "Unknown";
		}
		bytes=parseInt(bytes,10);
		if(bytes<1024){
			return bytes+" B";
		}else if(bytes<1048576){
			return (bytes/1024).toFixed(1)+" KB";
		}else if(bytes<1073741824){
			return (bytes/1048576).toFixed(1)+" MB";
		}else{
			return (bytes/1073741824).toFixed(1)+" GB";
		}
	},
	requestReview:function(url,resource,fsource){
		this.url=url;
		this.resource=resource;
		this.fsource=this.sourceLabel(fsource);

		openModalPanel("review_resource","Loading file list for " + this.escapeHtml(this.fsource) + "...");

		this.reviewCallback={
			success:this.handleSuccess,
			failure:this.handleFailure,
			cache:false,
			scope:this
		};

		YAHOO.util.Connect.asyncRequest('GET',this.url+'/files?format=json&XNAT_CSRF='+csrfToken,this.reviewCallback,null,this);
	},
	handleSuccess:function(o){
		closeModalPanel("review_resource");

		var files=[];
		try{
			var json=JSON.parse(o.responseText);
			files=json.ResultSet.Result;
		}catch(e){
			showMessage("page_body","Error","Failed to parse file listing.");
			return;
		}

		if(!files || files.length===0){
			showMessage("page_body","Info","No files found in resource " + this.escapeHtml(this.resource) + ".");
			return;
		}

		var html='<table style="width:100%;border-collapse:collapse;font:12px Arial,Helvetica,sans-serif;">';
		html+='<tr style="background-color:#ccc;font-weight:bold;">';
		html+='<th style="padding:6px;text-align:left;">File Name</th>';
		html+='<th style="padding:6px;text-align:right;">Size</th>';
		html+='<th style="padding:6px;text-align:center;">Download</th>';
		html+='</tr>';

		for(var i=0;i<files.length;i++){
			var file=files[i];
			var bgColor=(i%2===0)?'#fff':'#f5f5f5';
			var fileName=file.Name||'';
			var fileSize=XNAT.app.TriageResourceReviewer.formatFileSize(file.Size);
			var fileURI=file.URI||'';
			var downloadURL=serverRoot+XNAT.app.TriageResourceReviewer.encodeFilePath(fileURI);

			html+='<tr style="background-color:'+bgColor+';">';
			html+='<td style="padding:6px;">'+this.escapeHtml(fileName)+'</td>';
			html+='<td style="padding:6px;text-align:right;">&nbsp;'+fileSize+'</td>';
			html+='<td style="padding:6px;text-align:center;">&nbsp;<a href="'+this.escapeHtml(downloadURL)+'" style="text-decoration:none;" target="_blank">Download</a></td>';
			html+='</tr>';
		}

		html+='</table>';

		xmodal.open({
			title:'Review: '+this.escapeHtml(this.fsource),
			content:html,
			width:640,
			height:480,
			overflow:'auto',
			buttons:{
				close:{
					label:'Close',
					isDefault:true,
					close:true
				}
			}
		});
	},
	handleFailure:function(o){
		closeModalPanel("review_resource");
		var details=o.responseText ? ":<br><br>"+o.responseText : ".";
		showMessage("page_body","Error","Failed to retrieve file listing"+details);
	}
};
