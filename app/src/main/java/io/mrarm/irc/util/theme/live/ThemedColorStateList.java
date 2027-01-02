/*
 * Copyright (C) 2007 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.mrarm.irc.util.theme.live;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.util.AttributeSet;
import android.util.StateSet;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.util.Arrays;

import io.mrarm.irc.R;

/** A selector with resource-linked colors for the live theme preview. */
final class ThemedColorStateList {
    private int[] colors;
    private int[] colorRefs;
    private float[] alphas;
    private int[][] states;

    static ThemedColorStateList createFromXml(Resources resources,XmlPullParser parser,Resources.Theme theme)
            throws XmlPullParserException,IOException {
        AttributeSet attrs=Xml.asAttributeSet(parser);
        int type;
        do {type=parser.next();}while(type!=XmlPullParser.START_TAG&&type!=XmlPullParser.END_DOCUMENT);
        if(type!=XmlPullParser.START_TAG||!"selector".equals(parser.getName()))
            throw new XmlPullParserException("Invalid color state list");
        ThemedColorStateList result=new ThemedColorStateList();
        result.inflate(resources,parser,attrs,theme);
        return result;
    }

    private void inflate(Resources resources,XmlPullParser parser,AttributeSet attrs,Resources.Theme theme)
            throws XmlPullParserException,IOException {
        colors=new int[8];colorRefs=new int[8];alphas=new float[8];states=new int[8][];
        int count=0,depth=parser.getDepth()+1,type;
        while((type=parser.next())!=XmlPullParser.END_DOCUMENT) {
            if(type==XmlPullParser.END_TAG&&parser.getDepth()<depth)break;
            if(type!=XmlPullParser.START_TAG||parser.getDepth()!=depth||!"item".equals(parser.getName()))continue;
            if(count==colors.length)resize(count*2);
            TypedArray values=theme==null?resources.obtainAttributes(attrs,R.styleable.ColorStateListItem):
                    theme.obtainStyledAttributes(attrs,R.styleable.ColorStateListItem,0,0);
            try {
                alphas[count]=values.getFloat(R.styleable.ColorStateListItem_android_alpha,1f);
                colorRefs[count]=values.getResourceId(R.styleable.ColorStateListItem_android_color,0);
                colors[count]=withAlpha(values.getColor(R.styleable.ColorStateListItem_android_color,Color.MAGENTA),alphas[count]);
            }finally {values.recycle();}
            int n=attrs.getAttributeCount(),size=0;
            int[] spec=new int[n];
            for(int i=0;i<n;i++) {
                int attr=attrs.getAttributeNameResource(i);
                if(attr!=android.R.attr.color&&attr!=android.R.attr.alpha)
                    spec[size++]=attrs.getAttributeBooleanValue(i,false)?attr:-attr;
            }
            states[count++]=StateSet.trimStateSet(spec,size);
        }
        resize(count);
    }

    private void resize(int size) {
        colors=Arrays.copyOf(colors,size);colorRefs=Arrays.copyOf(colorRefs,size);
        alphas=Arrays.copyOf(alphas,size);states=Arrays.copyOf(states,size);
    }

    ColorStateList createColorStateList() {return new ColorStateList(states,colors.clone());}

    void attachToComponent(LiveThemeComponent component,Runnable changed) {
        for(int i=0;i<colorRefs.length;i++) {
            final int index=i;
            component.addColorProperty(colorRefs[i],color->{
                colors[index]=withAlpha(color,alphas[index]);
                changed.run();
            });
        }
    }

    private static int withAlpha(int color,float alpha) {
        int value=Math.max(0,Math.min(255,Math.round(Color.alpha(color)*alpha)));
        return (color&0xFFFFFF)|(value<<24);
    }
}
